package com.bacakita.app.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class EngineStatus { INITIALIZING, READY, UNAVAILABLE, LANGUAGE_MISSING }
enum class PlaybackStatus { IDLE, PLAYING, PAUSED }

data class TtsState(
    val engine: EngineStatus = EngineStatus.INITIALIZING,
    val playback: PlaybackStatus = PlaybackStatus.IDLE,
    /** Indeks paragraf yang sedang dibacakan (atau terakhir dibacakan saat jeda). */
    val currentIndex: Int = -1,
    val message: String? = null,
) {
    val needsEngineSettings: Boolean
        get() = engine == EngineStatus.UNAVAILABLE || engine == EngineStatus.LANGUAGE_MISSING
}

/** Helper murni untuk menghitung posisi karakter dan metadata utterance saat Jeda/Lanjutkan TTS. */
internal object TtsResumeHelper {
    data class UtteranceMeta(val generation: Int, val index: Int, val baseOffset: Int)

    fun formatUtteranceId(generation: Int, index: Int, baseOffset: Int): String =
        "$generation:$index:$baseOffset"

    fun parseUtteranceId(id: String?): UtteranceMeta? {
        val parts = id?.split(":") ?: return null
        if (parts.size != 3) return null
        val g = parts[0].toIntOrNull() ?: return null
        val i = parts[1].toIntOrNull() ?: return null
        val b = parts[2].toIntOrNull() ?: return null
        if (b < 0) return null
        return UtteranceMeta(g, i, b)
    }

    fun computeAbsoluteOffset(baseOffset: Int, rangeStart: Int, textLength: Int): Int {
        val safeLen = textLength.coerceAtLeast(0)
        return (baseOffset.coerceAtLeast(0) + rangeStart.coerceAtLeast(0)).coerceIn(0, safeLen)
    }

    /** Memotong sisa paragraf mulai dari [charOffset], melewati spasi pembuka. */
    fun sliceForSpeak(text: String, charOffset: Int): Pair<String, Int> {
        if (charOffset <= 0) return text to 0
        var start = charOffset.coerceIn(0, text.length)
        while (start < text.length && text[start].isWhitespace()) start++
        if (start >= text.length) return "" to text.length
        return text.substring(start) to start
    }
}

/**
 * F-03: pembungkus TextToSpeech Android.
 * Teks dibacakan per paragraf dengan antrean kecil (look-ahead) agar dokumen panjang tidak membanjiri antrean mesin.
 * Android TTS tidak punya "pause" asli: posisi kata dilacak melalui onRangeStart() sehingga Jeda/Lanjutkan
 * meneruskan dari posisi terakhir di dalam paragraf.
 */
class TtsController(context: Context) {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(TtsState())
    val state: StateFlow<TtsState> = _state.asStateFlow()

    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var paragraphs: List<String> = emptyList()
    private var generation = 0     // membatalkan callback dari sesi lama
    private var nextToQueue = 0
    private var currentCharOffset = 0

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val meta = TtsResumeHelper.parseUtteranceId(utteranceId) ?: return
            synchronized(lock) {
                if (meta.generation != generation) return
                currentCharOffset = meta.baseOffset
                _state.update { it.copy(playback = PlaybackStatus.PLAYING, currentIndex = meta.index) }
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            val meta = TtsResumeHelper.parseUtteranceId(utteranceId) ?: return
            synchronized(lock) {
                if (meta.generation != generation) return
                val textLen = paragraphs.getOrNull(meta.index)?.length ?: return
                currentCharOffset = TtsResumeHelper.computeAbsoluteOffset(meta.baseOffset, start, textLen)
            }
        }

        override fun onDone(utteranceId: String?) {
            val meta = TtsResumeHelper.parseUtteranceId(utteranceId) ?: return
            synchronized(lock) {
                if (meta.generation != generation) return
                if (meta.index >= paragraphs.lastIndex) {
                    currentCharOffset = 0
                    _state.update { it.copy(playback = PlaybackStatus.IDLE, currentIndex = -1) }
                } else if (nextToQueue < paragraphs.size) {
                    speakLocked(nextToQueue, TextToSpeech.QUEUE_ADD, 0)
                    nextToQueue++
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleError(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleError(utteranceId)
        }
    }

    init {
        tts = TextToSpeech(appContext) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _state.update {
                it.copy(
                    engine = EngineStatus.UNAVAILABLE,
                    message = "Mesin Text-to-Speech tidak tersedia di perangkat ini. Pastikan mesin suara (misalnya Google Text-to-Speech) terpasang dan aktif.",
                )
            }
            return
        }
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(listener)
        val result = engine.setLanguage(Locale.forLanguageTag("id-ID"))
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            _state.update {
                it.copy(
                    engine = EngineStatus.LANGUAGE_MISSING,
                    message = "Suara Bahasa Indonesia belum tersedia. Unduh data suara di pengaturan Text-to-Speech perangkat.",
                )
            }
        } else {
            _state.update { it.copy(engine = EngineStatus.READY, message = null) }
        }
    }

    fun start(list: List<String>, fromIndex: Int, fromCharOffset: Int = 0) {
        synchronized(lock) {
            val s = _state.value
            if (s.engine != EngineStatus.READY) {
                if (s.engine == EngineStatus.INITIALIZING) {
                    _state.update { it.copy(message = "Mesin suara masih disiapkan. Coba lagi sebentar lagi.") }
                }
                return
            }
            if (list.isEmpty()) return
            var from = fromIndex.coerceIn(0, list.lastIndex)
            var initialOffset = fromCharOffset.coerceAtLeast(0)
            val (firstSlice, resolvedOffset) = TtsResumeHelper.sliceForSpeak(list[from], initialOffset)
            if (firstSlice.isEmpty()) {
                if (from < list.lastIndex) {
                    from += 1
                    initialOffset = 0
                } else {
                    generation++
                    currentCharOffset = 0
                    tts?.stop()
                    _state.update { it.copy(playback = PlaybackStatus.IDLE, currentIndex = -1, message = null) }
                    return
                }
            } else {
                initialOffset = resolvedOffset
            }

            generation++
            paragraphs = list
            currentCharOffset = initialOffset
            tts?.stop()
            _state.update { it.copy(playback = PlaybackStatus.PLAYING, currentIndex = from, message = null) }
            val end = minOf(list.size, from + LOOKAHEAD)
            for (i in from until end) {
                val offset = if (i == from) initialOffset else 0
                speakLocked(i, if (i == from) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, offset)
            }
            nextToQueue = end
        }
    }

    fun pause() {
        synchronized(lock) {
            if (_state.value.playback != PlaybackStatus.PLAYING) return
            generation++
            tts?.stop()
            _state.update { it.copy(playback = PlaybackStatus.PAUSED) }
        }
    }

    fun resume() {
        synchronized(lock) {
            val s = _state.value
            if (s.playback != PlaybackStatus.PAUSED) return
            start(paragraphs, s.currentIndex, currentCharOffset)
        }
    }

    fun stop() {
        synchronized(lock) {
            generation++
            currentCharOffset = 0
            tts?.stop()
            _state.update {
                it.copy(
                    playback = PlaybackStatus.IDLE,
                    currentIndex = -1,
                    message = if (it.engine == EngineStatus.READY) null else it.message,
                )
            }
        }
    }

    /** Melepas sumber daya TTS. Dipanggil saat ViewModel dibersihkan. */
    fun shutdown() {
        synchronized(lock) {
            generation++
            currentCharOffset = 0
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }

    private fun speakLocked(index: Int, mode: Int, charOffset: Int) {
        val engine = tts ?: return
        val (textToSpeak, baseOffset) = TtsResumeHelper.sliceForSpeak(paragraphs[index], charOffset)
        if (textToSpeak.isEmpty()) return
        val utteranceId = TtsResumeHelper.formatUtteranceId(generation, index, baseOffset)
        val result = engine.speak(textToSpeak, mode, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            generation++
            currentCharOffset = 0
            _state.update {
                it.copy(playback = PlaybackStatus.IDLE, currentIndex = -1, message = "Gagal memulai pembacaan suara.")
            }
        }
    }

    private fun handleError(utteranceId: String?) {
        val meta = TtsResumeHelper.parseUtteranceId(utteranceId) ?: return
        synchronized(lock) {
            if (meta.generation != generation) return
            generation++
            currentCharOffset = 0
            tts?.stop()
            _state.update {
                it.copy(
                    playback = PlaybackStatus.IDLE,
                    currentIndex = -1,
                    message = "Terjadi kesalahan saat membacakan teks. Coba lagi.",
                )
            }
        }
    }

    private companion object {
        const val LOOKAHEAD = 3
    }
}