"""회의록 PWA 백엔드 (FastAPI).

실행: uvicorn backend.app:app --host 0.0.0.0 --port 8000
"""
import asyncio
import hmac
import json
import logging
import re
import time
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, File, Form, HTTPException, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from . import bus, config, diarize, finalize, llm, store, stt

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("app")

app = FastAPI(title="Meeting Notes")


@app.middleware("http")
async def require_password(request: Request, call_next):
    """ACCESS_PASSWORD가 설정돼 있으면 모든 /api 요청에 비밀번호를 요구한다.
    헤더 X-Access-Key, 또는 SSE처럼 헤더를 못 붙이는 경우 ?key= 로 받는다.
    (CORS 미들웨어가 바깥에 있도록 먼저 등록 → 401 응답에도 CORS 헤더가 붙는다)"""
    if config.ACCESS_PASSWORD and request.url.path.startswith("/api/") and request.method != "OPTIONS":
        given = request.headers.get("x-access-key") or request.query_params.get("key") or ""
        if not hmac.compare_digest(given.encode(), config.ACCESS_PASSWORD.encode()):
            await asyncio.sleep(1)  # 무차별 대입 속도 늦추기
            return JSONResponse({"detail": "비밀번호가 틀렸습니다."}, status_code=401)
    return await call_next(request)


app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"], allow_methods=["*"], allow_headers=["*"],
    allow_private_network=True,  # GitHub Pages(https) 화면 → 이 PC 서버(localhost) 호출 허용
)


_finalize_sem = asyncio.Semaphore(1)  # 8GB VRAM: 최종 처리는 한 번에 한 건
_summary_tasks: dict[str, asyncio.Task] = {}
_EXT = {"mp4": ".m4a", "aac": ".m4a", "m4a": ".m4a", "webm": ".webm", "ogg": ".ogg", "wav": ".wav", "mpeg": ".mp3", "mp3": ".mp3"}


@app.on_event("startup")
async def startup() -> None:
    store.reset_stuck_meetings()
    # 첫 청크가 늦게 전사되지 않도록 모델을 미리 올린다
    asyncio.get_running_loop().run_in_executor(None, _warmup)


def _warmup() -> None:
    try:
        stt.get_model()
    except Exception as e:  # noqa: BLE001
        log.error("음성인식 모델 준비 실패: %s", e)


def _need(meeting_id: str) -> dict:
    m = store.get_meeting(meeting_id)
    if not m:
        raise HTTPException(404, "회의를 찾을 수 없습니다.")
    return m


def _ext_for(mime: str, filename: str) -> str:
    suffix = Path(filename or "").suffix.lower()
    if suffix in {".m4a", ".webm", ".ogg", ".wav", ".mp3", ".mp4", ".aac", ".flac"}:
        return suffix
    for key, ext in _EXT.items():
        if key in (mime or ""):
            return ext
    return ".webm"


# ---------- 상태 ----------

@app.get("/api/health")
def health() -> dict:
    return {"stt": stt.model_info() or {"loading": True}, "llm": llm.status(), "diarization": diarize.status()}


# ---------- 회의 ----------

class CreateMeeting(BaseModel):
    title: str = ""


@app.post("/api/meetings")
def create_meeting(body: CreateMeeting) -> dict:
    return store.create_meeting(body.title.strip())


@app.get("/api/meetings")
def list_meetings() -> list[dict]:
    return store.list_meetings()


@app.get("/api/meetings/by-code/{code}")
def by_code(code: str) -> dict:
    m = store.find_by_code(code.strip())
    if not m:
        raise HTTPException(404, "해당 참여 코드의 회의가 없습니다.")
    return m


@app.get("/api/meetings/{meeting_id}")
def get_meeting(meeting_id: str) -> dict:
    m = _need(meeting_id)
    chunks = store.get_chunks(meeting_id)
    m["subtitles"] = [{"seq": c["seq"], "text": c["text"]} for c in chunks if c["text"]]
    m["max_seq"] = max((c["seq"] for c in chunks), default=0)  # 녹음 재개 시 이어서 번호 매기기
    return m


@app.post("/api/meetings/{meeting_id}/chunks")
async def upload_chunk(meeting_id: str, seq: int = Form(...), file: UploadFile = File(...)) -> dict:
    m = _need(meeting_id)
    if seq < 1:
        raise HTTPException(400, "seq는 1 이상이어야 합니다.")
    if m["status"] not in ("recording", "failed"):
        # 이미 종료된 회의: 늦게 도착한 재전송은 성공으로 응답해 클라이언트 큐를 비우게 한다
        return {"seq": seq, "duplicate": True, "ignored": "회의가 이미 종료되었습니다."}

    content = await file.read()
    if not content:
        raise HTTPException(400, "빈 청크입니다.")
    chunk_dir = config.AUDIO_DIR / meeting_id / "chunks"
    chunk_dir.mkdir(parents=True, exist_ok=True)
    path = chunk_dir / f"seq_{seq:06d}{_ext_for(file.content_type or '', file.filename or '')}"

    is_new = store.insert_chunk(meeting_id, seq, str(path), file.content_type or "")
    if not is_new:
        return {"seq": seq, "duplicate": True}  # 같은 seq 재전송: 아무것도 다시 하지 않음
    path.write_bytes(content)

    asyncio.create_task(_transcribe_live(meeting_id, seq, str(path)))
    return {"seq": seq, "duplicate": False}


async def _transcribe_live(meeting_id: str, seq: int, path: str) -> None:
    try:
        prompt = store.previous_text(meeting_id, seq)
        text = await asyncio.get_running_loop().run_in_executor(None, stt.transcribe_chunk, path, prompt)
    except Exception as e:  # noqa: BLE001
        log.warning("실시간 전사 실패 %s seq=%s: %s", meeting_id, seq, e)
        text = ""
    store.set_chunk_text(meeting_id, seq, text)
    if text:
        bus.publish(meeting_id, "subtitle", {"seq": seq, "text": text, "ts": time.time()})
    _maybe_live_summary(meeting_id)


def _maybe_live_summary(meeting_id: str) -> None:
    running = _summary_tasks.get(meeting_id)
    if running and not running.done():
        return
    if not store.claim_live_summary(meeting_id, config.LIVE_SUMMARY_INTERVAL_SEC):
        return

    async def job() -> None:
        text = store.live_text(meeting_id)
        if len(text) < 30:
            store.update_meeting(meeting_id, live_summary_at=0)  # 내용이 쌓이면 다시 시도
            return
        summary = await asyncio.get_running_loop().run_in_executor(None, llm.live_summary, text)
        if summary:
            summary["updated_at"] = time.strftime("%H:%M:%S")
            store.update_meeting(meeting_id, live_summary=summary)
            bus.publish(meeting_id, "summary", summary)

    _summary_tasks[meeting_id] = asyncio.create_task(job())


@app.get("/api/meetings/{meeting_id}/stream")
async def stream(meeting_id: str, request: Request) -> StreamingResponse:
    _need(meeting_id)

    async def gen():
        q = bus.subscribe(meeting_id)
        try:
            # 연결(또는 재연결) 직후 현재 상태 전체를 먼저 보낸다
            snap = get_meeting(meeting_id)
            yield f"event: snapshot\ndata: {json.dumps(snap, ensure_ascii=False)}\n\n"
            while not await request.is_disconnected():
                try:
                    ev = await asyncio.wait_for(q.get(), timeout=15)
                    yield f"event: {ev['event']}\ndata: {json.dumps(ev['data'], ensure_ascii=False)}\n\n"
                except asyncio.TimeoutError:
                    yield ": keep-alive\n\n"
        finally:
            bus.unsubscribe(meeting_id, q)

    return StreamingResponse(
        gen(), media_type="text/event-stream", headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}
    )


class FinishBody(BaseModel):
    num_speakers: Optional[int] = None


@app.post("/api/meetings/{meeting_id}/finish")
async def finish(meeting_id: str, body: FinishBody | None = None) -> dict:
    _need(meeting_id)
    if not store.get_chunks(meeting_id):
        raise HTTPException(400, "업로드된 녹음이 없습니다.")
    if store.try_start_finalize(meeting_id):
        bus.publish(meeting_id, "status", {"status": "processing_final", "stage": "대기 중"})
        num = body.num_speakers if body else None

        async def job() -> None:
            async with _finalize_sem:
                await asyncio.get_running_loop().run_in_executor(None, finalize.run, meeting_id, num)

        asyncio.create_task(job())
    m = _need(meeting_id)
    return {"status": m["status"], "stage": m["stage"]}


class SpeakerNames(BaseModel):
    names: dict[str, str]


@app.put("/api/meetings/{meeting_id}/speakers")
def set_speakers(meeting_id: str, body: SpeakerNames) -> dict:
    _need(meeting_id)
    names = {k: v.strip() for k, v in body.names.items() if v.strip()}
    store.update_meeting(meeting_id, speaker_names=names)
    return {"speaker_names": names}


class Rename(BaseModel):
    title: str


@app.put("/api/meetings/{meeting_id}/title")
def rename(meeting_id: str, body: Rename) -> dict:
    _need(meeting_id)
    store.update_meeting(meeting_id, title=body.title.strip() or "제목 없음")
    return {"ok": True}


@app.post("/api/upload")
async def upload_file(file: UploadFile = File(...), title: str = Form("")) -> dict:
    """녹음 파일을 통째로 올려 바로 최종 회의록을 만든다."""
    name = re.sub(r"\.[^.]+$", "", file.filename or "")
    m = store.create_meeting(title.strip() or name or "업로드한 녹음")
    chunk_dir = config.AUDIO_DIR / m["id"] / "chunks"
    chunk_dir.mkdir(parents=True, exist_ok=True)
    path = chunk_dir / f"seq_000001{_ext_for(file.content_type or '', file.filename or '')}"
    with path.open("wb") as f:
        while data := await file.read(1024 * 1024):
            f.write(data)
    store.insert_chunk(m["id"], 1, str(path), file.content_type or "")
    await finish(m["id"])
    return _need(m["id"])


# ---------- PWA 정적 파일 ----------

if config.FRONTEND_DIST.exists():
    app.mount("/assets", StaticFiles(directory=config.FRONTEND_DIST / "assets"), name="assets")

    @app.get("/{full_path:path}")
    def spa(full_path: str):
        target = (config.FRONTEND_DIST / full_path).resolve()
        if full_path and target.is_file() and config.FRONTEND_DIST.resolve() in target.parents:
            return FileResponse(target)
        return FileResponse(config.FRONTEND_DIST / "index.html")
