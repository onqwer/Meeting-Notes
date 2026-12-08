"""faster-whisper 음성인식. GPU(CUDA)를 먼저 시도하고 실패하면 CPU로 내려간다."""
import logging
import os
import re
import sys
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Optional

import numpy as np

from . import config

log = logging.getLogger("stt")
SAMPLE_RATE = 16000


def _add_cuda_dll_dirs() -> None:
    """pip로 설치한 nvidia-cublas / nvidia-cudnn DLL을 Windows가 찾을 수 있게 등록."""
    if sys.platform != "win32":
        return
    for base in map(Path, sys.path):
        nv = base / "nvidia"
        if not nv.is_dir():
            continue
        for bin_dir in nv.glob("*/bin"):
            os.add_dll_directory(str(bin_dir))
            os.environ["PATH"] = str(bin_dir) + os.pathsep + os.environ.get("PATH", "")


_add_cuda_dll_dirs()

from faster_whisper import WhisperModel, decode_audio  # noqa: E402

_model: Optional[WhisperModel] = None
_model_info: dict = {}
_load_lock = threading.Lock()
_infer_lock = threading.Lock()  # GPU 메모리 8GB 보호: 추론은 한 번에 하나씩


def _has_cuda() -> bool:
    try:
        import ctranslate2

        return ctranslate2.get_cuda_device_count() > 0
    except Exception:  # noqa: BLE001
        return False


def _try_load(device: str) -> WhisperModel:
    if device == "cuda":
        m = WhisperModel(config.WHISPER_MODEL, device="cuda", compute_type="float16")
        # 실제 추론까지 돌려봐야 DLL/아키텍처 문제를 확인할 수 있다
        list(m.transcribe(np.zeros(SAMPLE_RATE, dtype=np.float32), language=config.LANGUAGE)[0])
        _model_info.update(device="cuda", model=config.WHISPER_MODEL)
        return m
    m = WhisperModel(config.WHISPER_CPU_MODEL, device="cpu", compute_type="int8", cpu_threads=config.CPU_THREADS)
    _model_info.update(device="cpu", model=config.WHISPER_CPU_MODEL)
    return m


def get_model() -> WhisperModel:
    global _model
    with _load_lock:
        if _model is not None:
            return _model
        order = {"cuda": ["cuda"], "cpu": ["cpu"]}.get(config.WHISPER_DEVICE, ["cuda", "cpu"])
        if "cpu" in order and not _has_cuda():
            order = ["cpu"]  # 그램처럼 NVIDIA GPU가 없으면 큰 GPU 모델을 받지 않고 바로 CPU 모델로
        last_err: Exception | None = None
        for dev in order:
            try:
                _model = _try_load(dev)
                log.info("Whisper 로드 완료: %s", _model_info)
                return _model
            except Exception as e:  # noqa: BLE001
                last_err = e
                log.warning("Whisper %s 로드 실패: %s", dev, e)
        raise RuntimeError(f"음성인식 모델을 불러오지 못했습니다: {last_err}")


def model_info() -> dict:
    return dict(_model_info)


def load_audio(path: str | Path) -> np.ndarray:
    """m4a/webm/wav 등 어떤 형식이든 16kHz 모노 float32로 디코딩 (PyAV 내장 ffmpeg 사용)."""
    return decode_audio(str(path), sampling_rate=SAMPLE_RATE)


# ---------- 환각 걸러내기 ----------
# 말이 없는 구간(숨소리·잡음)이 VAD를 통과하면 Whisper가 짧은 글자를 지어내고,
# 그 결과가 다음 청크의 프롬프트로 들어가면 같은 글자가 계속 반복된다 (예: "QC" → "QCM QCM QCM").
_HANGUL = re.compile(r"[가-힣]")
_REPEAT = re.compile(r"(\S+)(?:\s+\1){2,}")  # 같은 어절 3번 이상 연속
_KNOWN_HALLUCINATIONS = (
    "시청해 주셔서 감사합니다", "시청해주셔서 감사합니다", "구독과 좋아요", "구독 좋아요",
    "좋아요와 구독", "자막 제공", "자막 by", "MBC 뉴스", "KBS 뉴스", "SBS 뉴스", "다음 영상에서 만나요",
)


def _norm(text: str) -> str:
    return re.sub(r"[\s.,!?~·…'\"-]+", "", text).lower()


def _looks_hallucinated(text: str, no_speech_prob: float, avg_logprob: float, compression_ratio: float) -> bool:
    t = text.strip()
    if not t:
        return True
    if no_speech_prob > 0.6 and avg_logprob < -1.0:  # Whisper 자체 무음 판정 기준
        return True
    if compression_ratio > 2.4:  # 같은 말이 계속 되풀이됨
        return True
    if any(_norm(h) in _norm(t) for h in _KNOWN_HALLUCINATIONS):
        return True
    # 한글이 하나도 없는 짧은 조각은 확신이 낮을 때만 버린다 ("OK", "PPT" 같은 진짜 발화는 보통 확신이 높다)
    if not _HANGUL.search(t) and len(_norm(t)) <= 6 and (no_speech_prob > 0.4 or avg_logprob < -0.8):
        return True
    return False


def _clean_segments(segments, prompt: str = "") -> list:
    """환각으로 보이는 세그먼트, 프롬프트를 되풀이한 세그먼트, 연달아 같은 세그먼트를 뺀다."""
    kept: list = []
    p = _norm(prompt)
    for s in segments:
        text = s.text.strip()
        if _looks_hallucinated(text, s.no_speech_prob, s.avg_logprob, s.compression_ratio):
            continue
        n = _norm(text)
        if p and len(n) <= 10 and n in p and s.avg_logprob < -0.5:  # 짧은 프롬프트 메아리
            continue
        # 말소리가 아닐 가능성이 높은데 직전 문장(프롬프트)을 따라 읽기 시작함 → 메아리
        if p and s.no_speech_prob > 0.5 and (n in p or n[:4] == p[:4] or p[-4:] in n):
            continue
        # 같은 어절이 3번 이상 연달아 나오는데 확신이 낮음 → "회의는 회의는 회의는" 류 반복 환각
        if _REPEAT.search(text) and (s.no_speech_prob > 0.3 or s.avg_logprob < -0.7):
            continue
        if kept and _norm(kept[-1].text) == n:  # 같은 조각 반복
            continue
        kept.append(s)
    return kept


def _usable_prompt(prompt: str) -> Optional[str]:
    """문맥 잇기용 프롬프트는 한글이 들어간 충분히 긴 문장일 때만 쓴다 (짧은 환각이 되먹임되는 것 방지)."""
    prompt = prompt.strip()
    if len(_norm(prompt)) < 6 or not _HANGUL.search(prompt):
        return None
    return prompt[-200:]


def transcribe_chunk(path: str | Path, prompt: str = "") -> str:
    """실시간 자막용 짧은 청크 전사. 직전 청크 문장을 프롬프트로 넣어 문맥을 잇는다."""
    audio = load_audio(path)
    if audio.size < SAMPLE_RATE * 0.3:
        return ""
    model = get_model()
    use_prompt = _usable_prompt(prompt)
    with _infer_lock:
        segments, _ = model.transcribe(
            audio,
            language=config.LANGUAGE,
            beam_size=1,
            vad_filter=True,
            vad_parameters={"min_silence_duration_ms": 300, "min_speech_duration_ms": 300},
            initial_prompt=use_prompt,
            condition_on_previous_text=False,
        )
        segments = _clean_segments(segments, use_prompt or "")
    text = " ".join(s.text.strip() for s in segments).strip()
    if prompt and _norm(text) and _norm(text) == _norm(prompt):  # 직전 청크를 그대로 되풀이
        return ""
    return text


@dataclass
class Word:
    text: str
    start: float
    end: float


def transcribe_words(audio: np.ndarray) -> list[Word]:
    """최종 회의록용 정밀 전사 (단어 단위 타임스탬프)."""
    model = get_model()
    words: list[Word] = []
    with _infer_lock:
        segments, _ = model.transcribe(
            audio,
            language=config.LANGUAGE,
            beam_size=5,
            vad_filter=True,
            word_timestamps=True,
            condition_on_previous_text=False,
            hallucination_silence_threshold=2.0,  # 긴 무음 사이에 끼어든 환각 구간 건너뛰기
        )
        for seg in _clean_segments(segments):
            for w in seg.words or []:
                if w.word.strip():
                    words.append(Word(w.word.strip(), float(w.start), float(w.end)))
    return words
