# 회의록 서버 실행 (처음이면 설치까지)
#   .\start.ps1           → 이 PC 혼자 사용: http://localhost:8000
#   .\start.ps1 -Tunnel   → 폴드·아이패드도 연결 (https 터널 주소 표시)
#   .\start.ps1 -SetPassword → 연결 비밀번호 바꾸기
# GPU(NVIDIA)가 없는 그램에서도 그대로 동작합니다 (CPU 음성인식, 요약 LLM 없음).
param([switch]$Tunnel, [switch]$SetPassword)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$hasGpu = [bool](Get-Command nvidia-smi -ErrorAction SilentlyContinue)

# ---------- 1. 파이썬 설치 ----------
if (-not (Test-Path .venv)) {
    if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
        Write-Host "파이썬이 없습니다. 아래 명령으로 설치한 뒤 새 터미널에서 다시 실행하세요." -ForegroundColor Yellow
        Write-Host "  winget install --id Python.Python.3.11"
        exit 1
    }
    Write-Host "[설치] 파이썬 패키지 설치 중 (처음 한 번, 몇 분 걸립니다)"
    python -m venv .venv
    .\.venv\Scripts\python -m pip install --upgrade pip
    .\.venv\Scripts\python -m pip install -r requirements.txt
    if ($hasGpu) { .\.venv\Scripts\python -m pip install -r requirements-gpu.txt }
}

# ---------- 2. 설정 파일(.env) ----------
function Get-EnvValue($name) {
    if (-not (Test-Path .env)) { return $null }
    $line = Get-Content .env -Encoding UTF8 | Where-Object { $_ -match "^\s*$name\s*=" } | Select-Object -First 1
    if ($line) { return ($line -split "=", 2)[1].Trim() } else { return $null }
}
function Set-EnvValue($name, $value) {
    $lines = @()
    if (Test-Path .env) { $lines = @(Get-Content .env -Encoding UTF8 | Where-Object { $_ -notmatch "^\s*$name\s*=" }) }
    $lines += "$name=$value"
    Set-Content .env $lines -Encoding UTF8
}

if (-not (Test-Path .env)) {
    if (-not $hasGpu) {
        # 그램 등 GPU 없는 PC: CPU 음성인식, 요약 LLM 끔
        Set-EnvValue "WHISPER_DEVICE" "cpu"
        Set-EnvValue "LLM_BASE_URL" ""
        Write-Host "GPU가 없는 PC로 설정했습니다 (CPU 음성인식, 요약 없음)."
    }
}

$pw = Get-EnvValue "ACCESS_PASSWORD"
if ($SetPassword -or -not $pw) {
    Write-Host ""
    Write-Host "다른 기기(폴드·아이패드)가 이 PC에 연결할 때 쓸 비밀번호를 정하세요." -ForegroundColor Cyan
    do { $pw = Read-Host "비밀번호 (4자 이상)" } while ($pw.Length -lt 4)
    Set-EnvValue "ACCESS_PASSWORD" $pw
    Write-Host "저장했습니다. 바꾸려면 .\start.ps1 -SetPassword"
}

# ---------- 3. 화면(PWA) ----------
$hasUi = Test-Path frontend\dist
if (-not $hasUi -and (Get-Command npm -ErrorAction SilentlyContinue)) {
    Write-Host "[설치] 화면 빌드 중"
    Push-Location frontend
    npm install
    npm run build
    Pop-Location
    $hasUi = $true
}
if ($hasUi) {
    $openUrl = "http://localhost:8000"
} else {
    # Node가 없는 PC: 화면은 GitHub Pages에서 열고 서버만 이 PC에서 실행
    $openUrl = "https://onqwer.github.io/Meeting-Notes/"
}

# ---------- 4. 터널 (선택) ----------
if ($Tunnel) {
    # 설치 직후에는 열려 있던 터미널의 PATH에 없을 수 있어 기본 설치 위치도 찾는다
    $cf = (Get-Command cloudflared -ErrorAction SilentlyContinue).Source
    if (-not $cf) {
        # winget이 없는 PC는 GitHub 릴리스의 cloudflared.exe를 %LOCALAPPDATA%\cloudflared 에 둔다
        $cf = @("${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe", "$env:ProgramFiles\cloudflared\cloudflared.exe", "$env:LOCALAPPDATA\cloudflared\cloudflared.exe") |
            Where-Object { Test-Path $_ } | Select-Object -First 1
    }
    if (-not $cf) {
        Write-Host "cloudflared가 없습니다. 설치: winget install --id Cloudflare.cloudflared"
        Write-Host "  (winget이 없으면 https://github.com/cloudflare/cloudflared/releases 의 cloudflared-windows-amd64.exe 를"
        Write-Host "   $env:LOCALAPPDATA\cloudflared\cloudflared.exe 로 저장)"
        exit 1
    }
    Start-Process $cf -ArgumentList "tunnel", "--metrics", "127.0.0.1:20241", "--url", "http://localhost:8000" -WindowStyle Minimized
    Write-Host "터널 주소 받는 중..."
    $url = $null
    for ($i = 0; $i -lt 30 -and -not $url; $i++) {
        Start-Sleep -Seconds 1
        try { $url = "https://" + (Invoke-RestMethod http://127.0.0.1:20241/quicktunnel -TimeoutSec 2).hostname } catch {}
    }
}

# ---------- 5. 안내 후 서버 시작 ----------
Write-Host ""
Write-Host "  이 PC에서 열기: $openUrl" -ForegroundColor Green
if (-not $hasUi) { Write-Host "    (처음 열 때 서버 주소에 http://localhost:8000 입력)" }
if ($Tunnel -and $url) {
    Set-Clipboard $url
    Write-Host "  폴드·아이패드: https://onqwer.github.io/Meeting-Notes/ → 서버 주소 $url (클립보드에 복사됨)" -ForegroundColor Green
} elseif ($Tunnel) {
    Write-Host "  터널 주소를 못 받았습니다. 작업 표시줄의 cloudflared 창을 확인하세요." -ForegroundColor Yellow
}
Write-Host "  비밀번호: .env 의 ACCESS_PASSWORD (바꾸기: .\start.ps1 -SetPassword)"
Write-Host "  끄려면 Ctrl+C"
Write-Host ""
Start-Process $openUrl
# Hugging Face Xet 다운로드가 0바이트에서 멈추는 경우가 있어 일반 HTTP 다운로드를 쓴다 (첫 실행 때 모델 받기)
$env:HF_HUB_DISABLE_XET = "1"
$env:HF_HUB_DISABLE_SYMLINKS_WARNING = "1"
.\.venv\Scripts\python -m uvicorn backend.app:app --host 0.0.0.0 --port 8000
