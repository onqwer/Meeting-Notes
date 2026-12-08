# 회의록 — 실시간 자막·라이브 요약·화자별 최종 회의록

한국어 회의를 녹음하면서 **실시간 자막**과 **라이브 요약**을 보고, 회의가 끝나면 전체 녹음으로 **화자별 정밀 회의록**을 만드는 PWA입니다.
모든 AI 처리는 로컬 PC(RTX 5060 8GB 기준)에서 돌아가며 외부 API를 쓰지 않습니다.

## 기기별 역할

| 기기 | 기본 역할 | 하는 일 |
|---|---|---|
| 갤럭시 Z 폴드8 | 녹음기 | 4초 단위로 녹음해 서버로 전송 (LTE 3Mbps에서도 충분) |
| LG 그램 | 녹음 + 자막 (단독) / 자막 보기 | 실시간 자막·라이브 요약 확인, 혼자 쓸 때는 직접 녹음 |
| 아이패드 | 자막·회의록 보기 | 회의 후 검수·화자 이름 정리. 폴드를 못 쓸 때 녹음기로 전환 |

앱을 열면 기기를 자동으로 인식해 역할을 정하고, 상단 버튼으로 언제든 바꿀 수 있습니다.
모든 기기는 PC에서 미리 정한 **비밀번호**로 서버에 연결하고, 다른 기기에서 녹음 중인 회의는 첫 화면 **진행 중인 회의**에서 바로 열어 자막을 봅니다.

## 처리 흐름

```
[폴드/그램/아이패드 PWA]
  4초 청크 녹음 → IndexedDB에 먼저 저장 → 업로드 (5초 타임아웃, 실패 시 자동 재전송)
        │
[FastAPI 서버 (이 PC)]
  ① 실시간: 청크마다 faster-whisper 전사 → SSE로 자막 푸시 → 90초마다 LLM 라이브 요약
  ② 종료 후: 청크 병합 → 정밀 전사(단어 타임스탬프) → pyannote 화자분리 → 화자 매칭 → LLM 회의록
```

- 같은 청크가 두 번 와도 `(회의, 순번)` 기본키로 한 번만 처리합니다 (재전송 멱등성).
- 순서가 뒤바뀌어 도착해도 순번대로 정렬해 이어 붙입니다.
- 네트워크가 끊겨도 녹음은 기기에 남아 있다가, 연결되면 순서대로 보냅니다. 앱을 다시 열어도 이어서 보냅니다.

## 그램(GPU·LLM 없는 노트북)에서 혼자 쓰기

1. 이 저장소를 받습니다: GitHub에서 **Code → Download ZIP** 후 압축 해제 (또는 `git clone`)
2. 파이썬이 없으면 설치: `winget install --id Python.Python.3.11` (설치 후 새 터미널)
3. 폴더에서 `.\start.ps1` 실행
   - 처음 한 번 패키지 설치(몇 분)와 **연결 비밀번호** 설정을 합니다.
   - GPU가 없으면 자동으로 CPU 음성인식(small 모델)으로, 요약 LLM은 끈 상태로 설정됩니다.
   - Node가 없으면 화면은 https://onqwer.github.io/Meeting-Notes/ 로 열리고, 서버 주소에 `http://localhost:8000`을 넣으면 됩니다.
4. 역할 **녹음 + 자막 (단독)** 으로 녹음합니다.

CPU 처리 속도(참고): 실시간 자막은 4초 조각마다 1~3초 뒤에 뜨고, 회의 종료 후 정밀본은 회의 길이의 약 0.3~0.8배 시간이 걸립니다
(1시간 회의 → 20~45분, 그램 CPU 성능에 따라 다름). 더 빠르게 하려면 `.env`에 `WHISPER_CPU_MODEL=base` (정확도는 낮아짐).

폴드를 녹음기로 붙이려면 `.\start.ps1 -Tunnel` → 폴드에서 Pages 주소를 열고 터미널에 표시된 서버 주소와 비밀번호를 입력합니다.

## 실행

```powershell
.\start.ps1
```

처음 실행하면 가상환경 설치와 PWA 빌드를 한 뒤 `http://localhost:8000`에서 서버가 뜹니다.
음성인식 모델(약 1.6GB)은 첫 실행 때 자동으로 받습니다.

### GitHub Pages로 열기

화면(PWA)은 https://onqwer.github.io/Meeting-Notes/ 에 자동 배포됩니다 (`main`에 푸시하면 갱신).
AI 처리는 계속 이 PC 서버가 하므로, 처음 열 때 **서버 주소**(아래 터널 https 주소)를 한 번 입력하면 기기에 저장됩니다.
Pages 주소는 바뀌지 않아서 폴드·아이패드 홈 화면에 한 번만 추가하면 되고, 터널 주소가 바뀌면 화면 아래 "서버 주소"만 고치면 됩니다.

### 폴드·아이패드에서 접속하기 (https 필요)

브라우저는 https 주소에서만 마이크를 허용합니다. 같은 와이파이라도 `http://192.168...`로는 녹음이 안 됩니다.

```powershell
winget install --id Cloudflare.cloudflared
.\start.ps1 -Tunnel
```

터널 창에 나오는 `https://xxxx.trycloudflare.com` 주소를 폴드·아이패드에서 열고 **홈 화면에 추가**하면 앱처럼 쓸 수 있습니다.
(빠른 터널 주소는 실행할 때마다 바뀝니다. 고정 주소가 필요하면 Cloudflare 계정으로 이름 있는 터널을 만드세요.)

### 요약 LLM (LM Studio)

1. LM Studio에서 모델을 불러오고 **Developer → Start Server** (기본 포트 1234)
2. 서버 첫 화면의 `요약 LLM` 표시가 초록색이면 연결된 것입니다.

**VRAM 8GB 주의:** 음성인식(large-v3-turbo)이 약 1.6GB를 쓰므로 LLM은 **4B 이하 모델(Q4, 약 3GB 이하)**을 권장합니다.
9B 모델(6.5GB)을 함께 올리면 VRAM이 부족해 LM Studio가 멈출 수 있습니다.
LLM이 꺼져 있어도 자막·전사·화자별 대화록은 정상으로 만들어지고, 요약만 빠집니다.

### 화자분리 (pyannote)

1. https://huggingface.co/pyannote/speaker-diarization-3.1 과 https://huggingface.co/pyannote/segmentation-3.0 에서 사용 동의
2. https://huggingface.co/settings/tokens 에서 읽기 토큰 발급
3. `.\.venv\Scripts\pip install pyannote.audio`
4. `.env.example`을 `.env`로 복사하고 `HF_TOKEN=` 에 토큰 입력 후 서버 재시작

설정하지 않으면 전체를 한 화자로 처리합니다.

## 개발

```powershell
# 터미널 1: 백엔드
.\.venv\Scripts\python -m uvicorn backend.app:app --reload --port 8000
# 터미널 2: 프론트엔드 (http://localhost:5173, /api는 8000으로 프록시)
cd frontend; npm run dev
```

| 경로 | 내용 |
|---|---|
| `backend/app.py` | API·SSE·정적 파일 |
| `backend/store.py` | SQLite (회의, 청크) |
| `backend/stt.py` | faster-whisper (GPU 우선, 실패 시 CPU) |
| `backend/diarize.py` | pyannote 화자분리 (선택) |
| `backend/llm.py` | LM Studio / Ollama 요약 |
| `backend/finalize.py` | 종료 후 정밀 처리 |
| `frontend/src/lib/env.ts` | 기기·네트워크 인식, 역할·녹음 옵션 결정 |
| `frontend/src/lib/recorder.ts` | 4초 청크 녹음·업로드·재전송, Wake Lock |
| `frontend/src/lib/chunkStore.ts` | IndexedDB 오프라인 보관 |

데이터(녹음·DB)는 `data/` 폴더에 저장되며 git에 올라가지 않습니다.
