"""SQLite 저장소. (meeting_id, seq) 기본키로 청크 중복 업로드를 막는다(멱등성)."""
import json
import random
import sqlite3
import threading
import time
import uuid
from typing import Any, Optional

from . import config

_lock = threading.Lock()
_conn = sqlite3.connect(config.DB_PATH, check_same_thread=False)
_conn.row_factory = sqlite3.Row
_conn.execute("PRAGMA journal_mode=WAL")
_conn.executescript(
    """
    CREATE TABLE IF NOT EXISTS meetings (
        id TEXT PRIMARY KEY,
        code TEXT NOT NULL,
        title TEXT NOT NULL,
        status TEXT NOT NULL,            -- recording | processing_final | completed | failed
        stage TEXT NOT NULL DEFAULT '',  -- 최종 처리 진행 단계 안내
        created_at REAL NOT NULL,
        live_summary TEXT,               -- JSON
        live_summary_at REAL NOT NULL DEFAULT 0,
        utterances TEXT,                 -- JSON: [{speaker,start,end,text}]
        minutes TEXT,                    -- Markdown
        speaker_names TEXT,              -- JSON: {"SPEAKER_00": "김팀장"}
        error TEXT
    );
    CREATE TABLE IF NOT EXISTS chunks (
        meeting_id TEXT NOT NULL,
        seq INTEGER NOT NULL,
        path TEXT NOT NULL,
        mime TEXT NOT NULL,
        text TEXT,                       -- 실시간 초안 전사 (NULL = 아직 전사 전)
        created_at REAL NOT NULL,
        PRIMARY KEY (meeting_id, seq)
    );
    CREATE INDEX IF NOT EXISTS idx_meetings_code ON meetings(code);
    """
)
_conn.commit()

_JSON_FIELDS = ("live_summary", "utterances", "speaker_names")


def _row_to_meeting(row: sqlite3.Row) -> dict[str, Any]:
    m = dict(row)
    for f in _JSON_FIELDS:
        m[f] = json.loads(m[f]) if m.get(f) else None
    return m


def create_meeting(title: str) -> dict[str, Any]:
    with _lock:
        active_codes = {
            r["code"]
            for r in _conn.execute(
                "SELECT code FROM meetings WHERE status IN ('recording','processing_final')"
            )
        }
        code = next(
            c for c in (f"{random.randint(0, 9999):04d}" for _ in range(1000)) if c not in active_codes
        )
        mid = time.strftime("mtg_%Y%m%d_%H%M%S_") + uuid.uuid4().hex[:4]
        _conn.execute(
            "INSERT INTO meetings (id, code, title, status, created_at) VALUES (?,?,?,?,?)",
            (mid, code, title or time.strftime("%Y-%m-%d %H:%M 회의"), "recording", time.time()),
        )
        _conn.commit()
    return get_meeting(mid)  # type: ignore[return-value]


def get_meeting(meeting_id: str) -> Optional[dict[str, Any]]:
    row = _conn.execute("SELECT * FROM meetings WHERE id=?", (meeting_id,)).fetchone()
    return _row_to_meeting(row) if row else None


def find_by_code(code: str) -> Optional[dict[str, Any]]:
    row = _conn.execute(
        "SELECT * FROM meetings WHERE code=? ORDER BY created_at DESC LIMIT 1", (code,)
    ).fetchone()
    return _row_to_meeting(row) if row else None


def list_meetings(limit: int = 50) -> list[dict[str, Any]]:
    rows = _conn.execute(
        "SELECT id, code, title, status, stage, created_at FROM meetings ORDER BY created_at DESC LIMIT ?",
        (limit,),
    ).fetchall()
    return [dict(r) for r in rows]


def update_meeting(meeting_id: str, **fields: Any) -> None:
    if not fields:
        return
    cols, vals = [], []
    for k, v in fields.items():
        cols.append(f"{k}=?")
        vals.append(json.dumps(v, ensure_ascii=False) if k in _JSON_FIELDS and v is not None else v)
    with _lock:
        _conn.execute(f"UPDATE meetings SET {', '.join(cols)} WHERE id=?", (*vals, meeting_id))
        _conn.commit()


def try_start_finalize(meeting_id: str) -> bool:
    """recording/failed 상태일 때만 processing_final로 전환. 중복 /finish 방지."""
    with _lock:
        cur = _conn.execute(
            "UPDATE meetings SET status='processing_final', stage='대기 중', error=NULL "
            "WHERE id=? AND status IN ('recording','failed')",
            (meeting_id,),
        )
        _conn.commit()
        return cur.rowcount == 1


def claim_live_summary(meeting_id: str, interval_sec: float) -> bool:
    """요약 주기가 지났을 때 한 번만 True (동시 요청 중복 요약 방지)."""
    now = time.time()
    with _lock:
        cur = _conn.execute(
            "UPDATE meetings SET live_summary_at=? WHERE id=? AND ?-live_summary_at>=?",
            (now, meeting_id, now, interval_sec),
        )
        _conn.commit()
        return cur.rowcount == 1


def insert_chunk(meeting_id: str, seq: int, path: str, mime: str) -> bool:
    """새 청크면 True, 이미 있는 seq면 False (재전송 중복)."""
    with _lock:
        cur = _conn.execute(
            "INSERT OR IGNORE INTO chunks (meeting_id, seq, path, mime, created_at) VALUES (?,?,?,?,?)",
            (meeting_id, seq, path, mime, time.time()),
        )
        _conn.commit()
        return cur.rowcount == 1


def set_chunk_text(meeting_id: str, seq: int, text: str) -> None:
    with _lock:
        _conn.execute("UPDATE chunks SET text=? WHERE meeting_id=? AND seq=?", (text, meeting_id, seq))
        _conn.commit()


def get_chunks(meeting_id: str) -> list[dict[str, Any]]:
    rows = _conn.execute(
        "SELECT seq, path, mime, text FROM chunks WHERE meeting_id=? ORDER BY seq", (meeting_id,)
    ).fetchall()
    return [dict(r) for r in rows]


def previous_text(meeting_id: str, seq: int) -> str:
    row = _conn.execute(
        "SELECT text FROM chunks WHERE meeting_id=? AND seq<? AND text IS NOT NULL AND text<>'' "
        "ORDER BY seq DESC LIMIT 1",
        (meeting_id, seq),
    ).fetchone()
    return row["text"] if row else ""


def live_text(meeting_id: str) -> str:
    return " ".join(c["text"] for c in get_chunks(meeting_id) if c["text"])


def reset_stuck_meetings() -> None:
    """서버가 최종 처리 도중 꺼졌다면 failed로 돌려 다시 시도할 수 있게 한다."""
    with _lock:
        _conn.execute(
            "UPDATE meetings SET status='failed', error='서버 재시작으로 최종 처리가 중단되었습니다. 다시 시도해 주세요.' "
            "WHERE status='processing_final'"
        )
        _conn.commit()
