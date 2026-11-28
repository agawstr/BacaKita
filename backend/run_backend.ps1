# Skrip menjalankan backend FastAPI BacaKita (untuk Emulator & HP fisik)
$ErrorActionPreference = "Stop"

$backendDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $backendDir

$venvPython = Join-Path $backendDir ".venv\Scripts\python.exe"
if (-not (Test-Path $venvPython)) {
    Write-Host "[ERROR] Virtual environment belum ditemukan di backend\.venv" -ForegroundColor Red
    Write-Host "Jalankan dulu:"
    Write-Host "  cd backend"
    Write-Host "  python -m venv .venv"
    Write-Host "  .\.venv\Scripts\pip.exe install -r requirements.txt"
    exit 1
}

$envFile = Join-Path $backendDir ".env"
if (-not (Test-Path $envFile) -and [string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    Write-Host "[PERINGATAN] File backend\.env belum ada dan GEMINI_API_KEY belum diset di environment." -ForegroundColor Yellow
    Write-Host "Salin backend\.env.example menjadi backend\.env lalu isi GEMINI_API_KEY Anda."
    Write-Host "Server tetap dijalankan, tetapi endpoint rekomendasi AI akan mengembalikan status 503."
}

Write-Host "Menjalankan BacaKita API di http://0.0.0.0:8000 ..." -ForegroundColor Cyan
Write-Host "Cek kesehatan server: http://127.0.0.1:8000/health"
Write-Host "Tekan Ctrl+C untuk menghentikan server."
& $venvPython -m uvicorn main:app --host 0.0.0.0 --port 8000
