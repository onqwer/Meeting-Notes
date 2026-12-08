"""회의 종료 후 정밀 처리: 청크 병합 → 정밀 전사 → 화자분리 → 화자 매칭 → LLM 회의록."""
import logging
from dataclasses import asdict, dataclass

import numpy as np
import soundfile as sf

from . import bus, config, diarize, llm, store, stt

log = logging.getLogger("finalize")


@dataclass
class Utterance:
    speaker: str
    start: float
    end: float
    text: str


def merge_chunks(meeting_id: str) -> np.ndarray:
    parts = []
    for c in store.get_chunks(meeting_id):
        try:
            parts.append(stt.load_audio(c["path"]))
        except Exception as e:  # noqa: BLE001  손상된 청크 1개 때문에 전체가 실패하지 않게
            log.warning("청크 디코딩 실패 %s seq=%s: %s", meeting_id, c["seq"], e)
    if not parts:
        raise RuntimeError("녹음된 오디오가 없습니다.")
    return np.concatenate(parts)


def assign_speakers(words: list[stt.Word], segments: list[dict], max_gap: float = 1.2) -> list[Utterance]:
    """단어마다 가장 많이 겹치는 화자 구간을 배정하고, 같은 화자의 연속 발화를 묶는다."""
    utterances: list[Utterance] = []
    for w in words:
        speaker = "SPEAKER_00"
        if segments:
            best = max(segments, key=lambda s: min(w.end, s["end"]) - max(w.start, s["start"]))
            if min(w.end, best["end"]) - max(w.start, best["start"]) <= 0:
                mid = (w.start + w.end) / 2
                best = min(segments, key=lambda s: min(abs(s["start"] - mid), abs(s["end"] - mid)))
            speaker = best["speaker"]
        last = utterances[-1] if utterances else None
        gap = w.start - last.end if last else 0.0
        # 같은 화자라도 문장이 끝나고 잠시 쉬었거나 너무 길어지면 문단을 나눈다 (읽기 편하게)
        sentence_break = last is not None and (
            (gap > 0.6 and last.text.rstrip().endswith((".", "?", "!", "다", "요"))) or len(last.text) > 280
        )
        if last and last.speaker == speaker and gap <= max_gap and not sentence_break:
            last.end = w.end
            last.text = f"{last.text} {w.text}"
        else:
            utterances.append(Utterance(speaker, w.start, w.end, w.text))
    return utterances


def _fmt(sec: float) -> str:
    return f"{int(sec // 60):02d}:{int(sec % 60):02d}"


def transcript_text(utterances: list[Utterance]) -> str:
    return "\n".join(f"[{u.speaker}] ({_fmt(u.start)}) {u.text}" for u in utterances)


def _stage(meeting_id: str, stage: str) -> None:
    store.update_meeting(meeting_id, stage=stage)
    bus.publish(meeting_id, "status", {"status": "processing_final", "stage": stage})


def run(meeting_id: str, num_speakers: int | None = None) -> None:
    """동기 함수 — 스레드에서 실행된다."""
    try:
        _stage(meeting_id, "오디오 병합 중")
        audio = merge_chunks(meeting_id)
        sf.write(config.AUDIO_DIR / meeting_id / "full.wav", audio, stt.SAMPLE_RATE)

        _stage(meeting_id, f"정밀 전사 중 (약 {len(audio) / stt.SAMPLE_RATE / 60:.0f}분 분량)")
        words = stt.transcribe_words(audio)

        _stage(meeting_id, "화자 분리 중")
        segments = diarize.diarize(audio, stt.SAMPLE_RATE, num_speakers)

        utterances = assign_speakers(words, segments)
        store.update_meeting(meeting_id, utterances=[asdict(u) for u in utterances])

        _stage(meeting_id, "회의록 작성 중 (LLM)")
        minutes = llm.final_minutes(transcript_text(utterances)) if utterances else None
        if not minutes:
            minutes = "## 요약\n\n_LLM 서버에 연결되지 않아 자동 요약을 만들지 못했습니다. 아래 화자별 대화록을 확인하세요._"

        store.update_meeting(meeting_id, minutes=minutes, status="completed", stage="")
        bus.publish(meeting_id, "status", {"status": "completed", "stage": ""})
    except Exception as e:  # noqa: BLE001
        log.exception("최종 처리 실패 %s", meeting_id)
        store.update_meeting(meeting_id, status="failed", stage="", error=str(e)[:500])
        bus.publish(meeting_id, "status", {"status": "failed", "error": str(e)[:500]})
