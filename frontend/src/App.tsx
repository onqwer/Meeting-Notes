import { useEffect, useState } from "react";
import {
  api,
  isStaticHost,
  normalizeServer,
  savedServer,
  serverBase,
  setServer,
  STATUS_LABEL,
  testServer,
  type Health,
  type Meeting,
} from "./lib/api";
import { chunkStore } from "./lib/chunkStore";
import { defaultRole, detectEnv, ROLE_LABEL, type Role } from "./lib/env";
import { MeetingView } from "./components/MeetingView";

const env = detectEnv();
const ROLE_KEY = "meeting-notes.role";

function loadRole(): Role {
  try {
    const r = localStorage.getItem(ROLE_KEY) as Role | null;
    if (r && r in ROLE_LABEL) return r;
  } catch {
    /* 사생활 보호 모드 */
  }
  return defaultRole(env);
}

function useHashRoute(): [string | null, (id: string | null) => void] {
  const read = () => decodeURIComponent(location.hash.match(/^#\/m\/(.+)$/)?.[1] ?? "") || null;
  const [id, setId] = useState(read);
  useEffect(() => {
    const on = () => setId(read());
    window.addEventListener("hashchange", on);
    return () => window.removeEventListener("hashchange", on);
  }, []);
  return [id, (next) => (location.hash = next ? `#/m/${encodeURIComponent(next)}` : "")];
}

export function App() {
  const [meetingId, go] = useHashRoute();
  const [role, setRoleState] = useState<Role>(loadRole);
  const setRole = (r: Role) => {
    setRoleState(r);
    try {
      localStorage.setItem(ROLE_KEY, r);
    } catch {
      /* 무시 */
    }
  };

  return (
    <div className="app">
      <header className="topbar">
        <button className="brand" onClick={() => go(null)}>
          회의록
        </button>
        <div className="role-switch" role="radiogroup" aria-label="이 기기의 역할">
          {(Object.keys(ROLE_LABEL) as Role[]).map((r) => (
            <button key={r} role="radio" aria-checked={role === r} className={role === r ? "on" : ""} onClick={() => setRole(r)}>
              {ROLE_LABEL[r]}
            </button>
          ))}
        </div>
      </header>
      {meetingId ? (
        <MeetingView key={meetingId} meetingId={meetingId} role={role} env={env} onBack={() => go(null)} />
      ) : (
        <Home role={role} onOpen={go} />
      )}
    </div>
  );
}

function Home({ role, onOpen }: { role: Role; onOpen: (id: string) => void }) {
  const [health, setHealth] = useState<Health | null>(null);
  const [meetings, setMeetings] = useState<Meeting[]>([]);
  const [unsent, setUnsent] = useState<Record<string, number>>({});
  const [title, setTitle] = useState("");
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  useEffect(() => {
    const load = () => {
      api.health().then(setHealth).catch(() => setHealth(null));
      api.list().then(setMeetings).catch((e) => setErr(`서버에 연결할 수 없습니다: ${e.message}`));
    };
    load();
    chunkStore.pendingMeetings().then(setUnsent).catch(() => undefined);
    const t = setInterval(load, 10000);
    return () => clearInterval(t);
  }, []);

  const run = async (fn: () => Promise<void>) => {
    setBusy(true);
    setErr("");
    try {
      await fn();
    } catch (e) {
      setErr((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  const canRecord = role !== "viewer";

  if (isStaticHost() && !serverBase()) {
    return (
      <main className="home">
        <ServerCard first />
      </main>
    );
  }

  return (
    <main className="home">
      <section className="card env">
        <div>
          <strong>{env.platformLabel}</strong> · 역할: {ROLE_LABEL[role]} · 네트워크: {navigator.onLine ? env.connection : "오프라인"}
        </div>
        {!env.isSecure && canRecord && (
          <p className="warn">이 주소는 https가 아니라서 마이크를 쓸 수 없습니다. PC에서는 localhost로, 폰·아이패드는 https 터널 주소로 접속하세요.</p>
        )}
        {health && (
          <div className="chips">
            <span className={health.stt.device ? "chip ok" : "chip"}>
              음성인식 {health.stt.device ? `${health.stt.model} · ${health.stt.device.toUpperCase()}` : "준비 중"}
            </span>
            <span className={health.llm.available ? "chip ok" : "chip bad"} title={health.llm.reason}>
              요약 LLM {health.llm.available ? health.llm.model : "꺼짐"}
            </span>
            <span className={health.diarization.available ? "chip ok" : "chip bad"} title={health.diarization.reason}>
              화자분리 {health.diarization.available ? "사용" : "꺼짐"}
            </span>
          </div>
        )}
      </section>

      {Object.keys(unsent).length > 0 && (
        <section className="card warn-card">
          <strong>아직 서버로 못 보낸 녹음이 있습니다.</strong>
          {Object.entries(unsent).map(([id, n]) => (
            <button key={id} className="link" onClick={() => onOpen(id)}>
              {id} ({n}조각) 열어서 전송하기
            </button>
          ))}
        </section>
      )}

      <div className="grid2">
        {canRecord && (
          <section className="card">
            <h2>새 회의 녹음</h2>
            <input placeholder="회의 제목 (비우면 날짜로)" value={title} onChange={(e) => setTitle(e.target.value)} />
            <button className="primary" disabled={busy} onClick={() => run(async () => onOpen((await api.create(title)).id))}>
              회의 만들기
            </button>
          </section>
        )}
        <section className="card">
          <h2>참여 코드로 보기</h2>
          <p className="muted">녹음 기기 화면의 4자리 코드를 입력하면 실시간 자막을 봅니다.</p>
          <form
            className="row"
            onSubmit={(e) => {
              e.preventDefault();
              run(async () => onOpen((await api.byCode(code)).id));
            }}
          >
            <input inputMode="numeric" maxLength={4} placeholder="0000" value={code} onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))} className="code-input" />
            <button className="primary" disabled={busy || code.length !== 4}>
              들어가기
            </button>
          </form>
        </section>
        <section className="card">
          <h2>녹음 파일로 만들기</h2>
          <p className="muted">이미 녹음한 파일(m4a, mp3, wav 등)을 올리면 최종 회의록을 만듭니다.</p>
          <label className={`file-btn ${busy ? "disabled" : ""}`}>
            파일 선택
            <input
              type="file"
              accept="audio/*,video/mp4,.m4a,.mp3,.wav,.webm"
              disabled={busy}
              onChange={(e) => {
                const f = e.target.files?.[0];
                if (f) run(async () => onOpen((await api.upload(f, "")).id));
              }}
            />
          </label>
        </section>
      </div>

      {err && <p className="error">{err}</p>}

      {isStaticHost() && <ServerCard />}

      <section className="card">
        <h2>회의 목록</h2>
        {meetings.length === 0 && <p className="muted">아직 회의가 없습니다.</p>}
        <ul className="meeting-list">
          {meetings.map((m) => (
            <li key={m.id}>
              <button onClick={() => onOpen(m.id)}>
                <span className="title">{m.title}</span>
                <span className={`badge ${m.status}`}>{STATUS_LABEL[m.status]}</span>
                <span className="muted">{new Date(m.created_at * 1000).toLocaleString("ko-KR", { dateStyle: "short", timeStyle: "short" })}</span>
              </button>
            </li>
          ))}
        </ul>
      </section>
    </main>
  );
}

/** GitHub Pages에서 열었을 때: AI 서버(이 PC) 주소를 입력·확인 */
function ServerCard({ first = false }: { first?: boolean }) {
  const [value, setValue] = useState(savedServer());
  const [msg, setMsg] = useState("");
  const [busy, setBusy] = useState(false);

  const save = async () => {
    const url = normalizeServer(value);
    setBusy(true);
    setMsg("");
    try {
      if (location.protocol === "https:" && url.startsWith("http://") && !/\/\/(localhost|127\.0\.0\.1)/.test(url)) {
        throw new Error("https 페이지에서는 https 서버 주소만 쓸 수 있습니다. 터널 주소(https://...trycloudflare.com)를 넣어 주세요.");
      }
      const h = await testServer(url);
      setServer(url);
      setMsg(`연결됨 — 음성인식 ${h.stt.device ?? "준비 중"}`);
      setTimeout(() => location.reload(), 600);
    } catch (e) {
      setMsg(`연결 실패: ${(e as Error).message}`);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className={`card ${first ? "server-first" : ""}`}>
      <h2>{first ? "AI 서버 연결" : "서버 주소"}</h2>
      {first && (
        <p className="muted">
          녹음 전사와 요약은 PC(AI 서버)에서 처리합니다. PC에서 <code>start.ps1 -Tunnel</code>을 실행하고 표시되는 https 주소를 넣어 주세요.
        </p>
      )}
      <form
        className="row"
        onSubmit={(e) => {
          e.preventDefault();
          void save();
        }}
      >
        <input placeholder="https://xxxx.trycloudflare.com" value={value} onChange={(e) => setValue(e.target.value)} inputMode="url" autoCapitalize="off" autoCorrect="off" />
        <button className="primary" disabled={busy || !value.trim()}>
          {busy ? "확인 중…" : "연결"}
        </button>
      </form>
      {msg && <p className={msg.startsWith("연결됨") ? "muted" : "error"}>{msg}</p>}
    </section>
  );
}
