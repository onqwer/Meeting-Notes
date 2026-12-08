# 회의록 서버 실행 (처음이면 설치까지)
#   .\start.ps1           → 서버 실행 (http://localhost:8000)
#   .\start.ps1 -Tunnel   → 서버 + cloudflared https 터널 (폴드·아이패드 접속용)
param([switch]$Tunnel)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not (Test-Path .venv)) {
    Write-Host "[1/3] 파이썬 가상환경 만들기"
    python -m venv .venv
    .\.venv\Scripts\python -m pip install --upgrade pip
    .\.venv\Scripts\python -m pip install -r requirements.txt
}
if (-not (Test-Path frontend\dist)) {
    Write-Host "[2/3] PWA 빌드"
    Push-Location frontend
    npm install
    npm run build
    Pop-Location
}

if ($Tunnel) {
    # 설치 직후에는 열려 있던 터미널의 PATH에 없을 수 있어 기본 설치 위치도 찾는다
    $cf = (Get-Command cloudflared -ErrorAction SilentlyContinue).Source
    if (-not $cf) {
        $cf = @("${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe", "$env:ProgramFiles\cloudflared\cloudflared.exe") |
            Where-Object { Test-Path $_ } | Select-Object -First 1
    }
    if (-not $cf) {
        Write-Host "cloudflared가 없습니다. 설치: winget install --id Cloudflare.cloudflared"
        exit 1
    }
    Start-Process $cf -ArgumentList "tunnel", "--url", "http://localhost:8000"
    Write-Host "터널 창에 표시되는 https://....trycloudflare.com 주소를 폴드·아이패드에서 여세요."
}

Write-Host "[3/3] 서버 시작: http://localhost:8000"
.\.venv\Scripts\python -m uvicorn backend.app:app --host 0.0.0.0 --port 8000
