"""faster-whisper 음성인식. GPU(CUDA)를 먼저 시도하고 실패하면 CPU로 내려간다."""
import logging
import os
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


def transcribe_chunk(path: str | Path, prompt: str = "") -> str:
    """실시간 자막용 짧은 청크 전사. 직전 청크 문장을 프롬프트로 넣어 문맥을 잇는다."""
    audio = load_audio(path)
    if audio.size < SAMPLE_RATE * 0.3:
        return ""
    model = get_model()
    with _infer_lock:
        segments, _ = model.transcribe(
            audio,
            language=config.LANGUAGE,
            beam_size=1,
            vad_filter=True,
            vad_parameters={"min_silence_duration_ms": 300},
            initial_prompt=prompt[-200:] or None,
            condition_on_previous_text=False,
        )
        return " ".join(s.text.strip() for s in segments).strip()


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
        )
        for seg in segments:
            for w in seg.words or []:
                if w.word.strip():
                    words.append(Word(w.word.strip(), float(w.start), float(w.end)))
    return words
