"""화자분리 (pyannote.audio, 선택 기능).

사용 조건: `pip install pyannote.audio` + .env에 HF_TOKEN + Hugging Face에서
pyannote/speaker-diarization-3.1, pyannote/segmentation-3.0 사용 동의.
조건이 안 맞으면 전체를 한 화자(SPEAKER_00)로 처리한다.
"""
import logging
import threading
from typing import Any, Optional

import numpy as np

from . import config

log = logging.getLogger("diarize")
_pipeline: Any = None
_lock = threading.Lock()
_unavailable_reason: Optional[str] = None


def _get_pipeline() -> Any:
    global _pipeline, _unavailable_reason
    with _lock:
        if _pipeline is not None or _unavailable_reason:
            return _pipeline
        if not config.HF_TOKEN:
            _unavailable_reason = "HF_TOKEN 미설정"
            return None
        try:
            import torch
            from pyannote.audio import Pipeline

            try:
                p = Pipeline.from_pretrained(config.DIARIZATION_MODEL, token=config.HF_TOKEN)
            except TypeError:  # pyannote 3.x
                p = Pipeline.from_pretrained(config.DIARIZATION_MODEL, use_auth_token=config.HF_TOKEN)
            if p is None:
                raise RuntimeError("모델 접근 거부 (Hugging Face 사용 동의 필요)")
            if torch.cuda.is_available():
                p.to(torch.device("cuda"))
            _pipeline = p
        except Exception as e:  # noqa: BLE001
            _unavailable_reason = f"{type(e).__name__}: {e}"[:300]
            log.warning("화자분리 비활성화: %s", _unavailable_reason)
        return _pipeline


def status() -> dict[str, Any]:
    if _pipeline is not None:
        return {"available": True}
    if _unavailable_reason:
        return {"available": False, "reason": _unavailable_reason}
    if not config.HF_TOKEN:
        return {"available": False, "reason": "HF_TOKEN 미설정"}
    try:
        import pyannote.audio  # noqa: F401

        return {"available": True, "note": "첫 최종 처리 때 모델을 불러옵니다"}
    except ImportError:
        return {"available": False, "reason": "pyannote.audio 미설치"}


def diarize(audio: np.ndarray, sample_rate: int, num_speakers: Optional[int] = None) -> list[dict]:
    """[{speaker, start, end}] 반환. 사용할 수 없으면 빈 리스트."""
    pipeline = _get_pipeline()
    if pipeline is None:
        return []
    import torch

    kwargs = {"num_speakers": num_speakers} if num_speakers else {}
    out = pipeline({"waveform": torch.from_numpy(audio).unsqueeze(0), "sample_rate": sample_rate}, **kwargs)
    annotation = getattr(out, "speaker_diarization", out)  # pyannote 4.x는 래퍼 객체를 반환
    return [
        {"speaker": spk, "start": float(turn.start), "end": float(turn.end)}
        for turn, _, spk in annotation.itertracks(yield_label=True)
    ]
