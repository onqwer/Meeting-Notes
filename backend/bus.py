"""회의별 실시간 이벤트(자막·요약·상태) 발행/구독. 서버 프로세스 1개 기준."""
import asyncio
from collections import defaultdict
from typing import Any

_subscribers: dict[str, set[asyncio.Queue]] = defaultdict(set)


def subscribe(meeting_id: str) -> asyncio.Queue:
    q: asyncio.Queue = asyncio.Queue(maxsize=500)
    _subscribers[meeting_id].add(q)
    return q


def unsubscribe(meeting_id: str, q: asyncio.Queue) -> None:
    _subscribers[meeting_id].discard(q)
    if not _subscribers[meeting_id]:
        _subscribers.pop(meeting_id, None)


def publish(meeting_id: str, event: str, data: Any) -> None:
    for q in list(_subscribers.get(meeting_id, ())):
        try:
            q.put_nowait({"event": event, "data": data})
        except asyncio.QueueFull:
            pass  # 느린 구독자는 건너뜀 (재연결 시 전체 상태를 다시 받음)
