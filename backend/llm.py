"""회의 요약 LLM. OpenAI 호환 API(LM Studio / Ollama)를 호출하고, 없으면 요약 없이 진행한다."""
import json
import logging
import re
from typing import Any, Optional

import httpx

from . import config

log = logging.getLogger("llm")


def _pick_model(client: httpx.Client) -> str:
    if config.LLM_MODEL:
        return config.LLM_MODEL
    r = client.get(f"{config.LLM_BASE_URL}/models")
    r.raise_for_status()
    models = [m["id"] for m in r.json().get("data", []) if "embed" not in m["id"].lower()]
    if not models:
        raise RuntimeError("LLM 서버에 불러온 모델이 없습니다.")
    return models[0]


def status() -> dict[str, Any]:
    if not config.LLM_BASE_URL:
        return {"available": False, "reason": "사용 안 함 (LLM_BASE_URL 비어 있음)"}
    try:
        with httpx.Client(timeout=2.0) as c:
            return {"available": True, "model": _pick_model(c), "base_url": config.LLM_BASE_URL}
    except Exception as e:  # noqa: BLE001
        return {"available": False, "base_url": config.LLM_BASE_URL, "reason": str(e)[:200]}


def chat(system: str, user: str, timeout: float = 300.0) -> str:
    if not config.LLM_BASE_URL:
        raise RuntimeError("요약 LLM 사용 안 함")
    with httpx.Client(timeout=timeout, headers={"Authorization": f"Bearer {config.LLM_API_KEY}"}) as c:
        model = _pick_model(c)
        r = c.post(
            f"{config.LLM_BASE_URL}/chat/completions",
            json={
                "model": model,
                "temperature": 0.2,
                "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            },
        )
        r.raise_for_status()
        text = r.json()["choices"][0]["message"]["content"] or ""
        # 추론형 모델의 <think> 블록 제거
        return re.sub(r"<think>.*?</think>", "", text, flags=re.S).strip()


LIVE_SYSTEM = (
    "너는 한국어 회의 서기다. 실시간 음성인식 초안(오탈자가 있을 수 있음)을 읽고 지금까지의 회의를 정리한다. "
    '반드시 JSON 한 개만 출력한다: {"summary": "2~4문장 요약", "topics": ["안건"], "action_items": ["할 일"]}'
)


def live_summary(text: str) -> Optional[dict[str, Any]]:
    try:
        raw = chat(LIVE_SYSTEM, text[-12000:], timeout=120.0)
        m = re.search(r"\{.*\}", raw, flags=re.S)
        data = json.loads(m.group(0)) if m else {"summary": raw}
        return {
            "summary": str(data.get("summary", "")).strip(),
            "topics": [str(x) for x in data.get("topics", []) if x][:8],
            "action_items": [str(x) for x in data.get("action_items", []) if x][:10],
        }
    except Exception as e:  # noqa: BLE001
        log.warning("라이브 요약 실패: %s", e)
        return None


FINAL_SYSTEM = (
    "너는 한국어 회의록 작성자다. 화자별 타임스탬프 전사본을 받아 Markdown 회의록을 작성한다.\n"
    "규칙:\n"
    "- 음성인식 오탈자는 문맥에 맞게 바로잡되 없는 내용을 지어내지 않는다.\n"
    "- 대화 속 호칭(예: '김팀장님')으로 화자 이름을 추론할 수 있으면 '화자 추정' 절에 SPEAKER 라벨과 함께 적고, 불확실하면 적지 않는다.\n"
    "- 형식: '## 요약' (3~5문장), '## 안건별 논의', '## 결정 사항', '## 액션 아이템' (담당자·기한이 언급되면 포함), '## 화자 추정'.\n"
    "- 회의록 본문만 출력한다."
)


def final_minutes(transcript: str) -> Optional[str]:
    try:
        # 8GB VRAM 로컬 모델의 문맥 한도를 고려해 너무 길면 앞뒤를 남기고 자른다
        if len(transcript) > 24000:
            transcript = transcript[:12000] + "\n...(중략)...\n" + transcript[-12000:]
        return chat(FINAL_SYSTEM, transcript, timeout=600.0)
    except Exception as e:  # noqa: BLE001
        log.warning("최종 회의록 요약 실패: %s", e)
        return None
