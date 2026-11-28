package com.bacakita.app

import com.bacakita.app.tts.TtsResumeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TtsPositionTest {

    @Test
    fun formatAndParseUtteranceId() {
        val id = TtsResumeHelper.formatUtteranceId(generation = 3, index = 2, baseOffset = 45)
        val parsed = TtsResumeHelper.parseUtteranceId(id)
        assertEquals(TtsResumeHelper.UtteranceMeta(3, 2, 45), parsed)
    }

    @Test
    fun parseInvalidUtteranceIdReturnsNull() {
        assertNull(TtsResumeHelper.parseUtteranceId(null))
        assertNull(TtsResumeHelper.parseUtteranceId("1:2"))
        assertNull(TtsResumeHelper.parseUtteranceId("1:2:-5"))
        assertNull(TtsResumeHelper.parseUtteranceId("a:b:c"))
    }

    @Test
    fun sliceForSpeakContinuesFromMiddleOfParagraph() {
        val text = "Membaca adalah kegiatan sehari-hari yang menyenangkan."
        val offset = text.indexOf("kegiatan")
        val (slice, resolved) = TtsResumeHelper.sliceForSpeak(text, offset)
        assertEquals("kegiatan sehari-hari yang menyenangkan.", slice)
        assertEquals(offset, resolved)
    }

    @Test
    fun sliceForSpeakSkipsLeadingWhitespace() {
        val text = "Satu dua tiga"
        val (slice, resolved) = TtsResumeHelper.sliceForSpeak(text, 4) // menunjuk ke spasi sebelum "dua"
        assertEquals("dua tiga", slice)
        assertEquals(5, resolved)
    }

    @Test
    fun sliceForSpeakAtEndReturnsEmpty() {
        val text = "Halo dunia."
        val (slice, resolved) = TtsResumeHelper.sliceForSpeak(text, text.length + 10)
        assertEquals("", slice)
        assertEquals(text.length, resolved)
    }

    @Test
    fun repeatedPauseResumeAccumulatesOffsetAccurately() {
        val text = "Kalimat pertama selesai. Kalimat kedua dimulai. Kalimat ketiga berakhir."
        // Pause pertama pada kata "Kalimat" kedua
        val firstPauseOffset = TtsResumeHelper.computeAbsoluteOffset(
            baseOffset = 0,
            rangeStart = text.indexOf("Kalimat kedua"),
            textLength = text.length,
        )
        val (firstResumeSlice, firstBase) = TtsResumeHelper.sliceForSpeak(text, firstPauseOffset)
        assertEquals("Kalimat kedua dimulai. Kalimat ketiga berakhir.", firstResumeSlice)

        // Pause kedua pada kata "Kalimat" ketiga relatif terhadap potongan pertama
        val secondRangeStart = firstResumeSlice.indexOf("Kalimat ketiga")
        val secondPauseOffset = TtsResumeHelper.computeAbsoluteOffset(
            baseOffset = firstBase,
            rangeStart = secondRangeStart,
            textLength = text.length,
        )
        val (secondResumeSlice, _) = TtsResumeHelper.sliceForSpeak(text, secondPauseOffset)
        assertEquals("Kalimat ketiga berakhir.", secondResumeSlice)
    }
}