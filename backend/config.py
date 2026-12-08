"""환경 설정. 모든 값은 환경변수(.env)로 덮어쓸 수 있다."""
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def _load_dotenv() -> None:
    env_path = ROOT / ".env"
    if not env_path.exists():
        return
    for line in env_path.read_text(encoding="utf-8-sig").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))


_load_dotenv()

DATA_DIR = Path(os.getenv("DATA_DIR", ROOT / "data"))
AUDIO_DIR = DATA_DIR / "audio"
DB_PATH = DATA_DIR / "meetings.db"
FRONTEND_DIST = ROOT / "frontend" / "dist"

# 음성인식 (faster-whisper)
WHISPER_MODEL = os.getenv("WHISPER_MODEL", "large-v3-turbo")
WHISPER_CPU_MODEL = os.getenv("WHISPER_CPU_MODEL", "small")  # GPU를 못 쓸 때
WHISPER_DEVICE = os.getenv("WHISPER_DEVICE", "auto")  # auto | cuda | cpu
CPU_THREADS = int(os.getenv("CPU_THREADS", "0"))  # 0 = 자동
LANGUAGE = os.getenv("LANGUAGE", "ko")

# 화자분리 (pyannote, 선택) — HF_TOKEN이 있고 pyannote.audio가 설치돼 있을 때만 사용
HF_TOKEN = os.getenv("HF_TOKEN", "")
DIARIZATION_MODEL = os.getenv("DIARIZATION_MODEL", "pyannote/speaker-diarization-3.1")

# 요약 LLM (OpenAI 호환 API: LM Studio 기본 1234, Ollama는 http://localhost:11434/v1)
# 비우면 요약 없이 동작 (그램처럼 LLM을 안 쓰는 PC)
LLM_BASE_URL = os.getenv("LLM_BASE_URL", "http://localhost:1234/v1")
LLM_MODEL = os.getenv("LLM_MODEL", "")  # 비우면 서버의 첫 번째 모델 사용
LLM_API_KEY = os.getenv("LLM_API_KEY", "local")

# 기기 연결 비밀번호. 비우면 비밀번호 없이 접속(PC 혼자 쓸 때만 권장)
ACCESS_PASSWORD = os.getenv("ACCESS_PASSWORD", "")

LIVE_SUMMARY_INTERVAL_SEC = float(os.getenv("LIVE_SUMMARY_INTERVAL_SEC", "90"))

DATA_DIR.mkdir(parents=True, exist_ok=True)
AUDIO_DIR.mkdir(parents=True, exist_ok=True)
