import { useCallback, useEffect, useRef, useState } from "react";
import { api, STATUS_LABEL, type LiveSummary, type Meeting, type Subtitle } from "../lib/api";
import { chunkStore } from "../lib/chunkStore";
import { recorderOptions, type DetectedEnv, type Role } from "../lib/env";
import { ChunkRecorder, ChunkUploader } from "../lib/recorder";
import { MinutesView } from "./MinutesView";

const SSE_FALLBACK_MS = 5000; // 이 시간 안에 snapshot이 안 오면 폴링으로 전환
const POLL_MS = 2500;

interface Props {
  meetingId: string;
  role: Role;
  env: DetectedEnv;
  onBack: () => void;
}

export function MeetingView({ meetingId, role, env, onBack }: Props) {
  const [meeting, setMeeting] = useState<Meeting | null>(null);
  const [subs, setSubs] = useState<Subtitle[]>([]);
  const [summary, setSummary] = useState<LiveSummary | null>(null);
  const [connected, setConnected] = useState(false);
  const [err, setErr] = useState("");

  const [polling, setPolling] = useState(false);
  const sseOk = useRef(false);

  const reload = useCallback(() => api.get(meetingId).then(setMeeting).catch((e) => setErr(e.message)), [meetingId]);

  // 실시간 이벤트 구독 (SSE). 끊기면 브라우저가 자동 재연결하고, 재연결 때 전체 상태(snapshot)를 다시 받는다.
  // cloudflared 빠른 터널(trycloudflare)은 SSE 본문을 스트림이 끝날 때까지 묶어 두므로,
  // 연결 후 몇 초 안에 snapshot이 오지 않으면 주기적 조회(폴링)로 대신한다.
  useEffect(() => {
    reload();
    sseOk.current = false;
    setPolling(false);
    const fallback = window.setTimeout(() => {
      if (!sseOk.current) setPolling(true);
    }, SSE_FALLBACK_MS);
    const es = new EventSource(api.streamUrl(meetingId));
    es.onopen = () => setConnected(true);
    es.onerror = () => setConnected(false);
    es.addEventListener("snapshot", (e) => {
      sseOk.current = true;
      setPolling(false);
      const m = JSON.parse((e as MessageEvent).data) as Meeting;
      setMeeting(m);
      setSubs(m.subtitles ?? []);
      setSummary(m.live_summary);
    });
    es.addEventListener("subtitle", (e) => {
      const s = JSON.parse((e as MessageEvent).data) as Subtitle;
      setSubs((prev) => (prev.some((x) => x.seq === s.seq) ? prev : [...prev, s].sort((a, b) => a.seq - b.seq)));
    });
    es.addEventListener("summary", (e) => setSummary(JSON.parse((e as MessageEvent).data)));
    es.addEventListener("status", (e) => {
      const d = JSON.parse((e as MessageEvent).data) as { status: Meeting["status"]; stage?: string; error?: string };
      setMeeting((m) => (m ? { ...m, status: d.status, stage: d.stage ?? "", error: d.error ?? m.error } : m));
      if (d.status === "completed" || d.status === "failed") reload();
    });
    return () => {
      window.clearTimeout(fallback);
      es.close();
    };
  }, [meetingId, reload]);

  // SSE가 막혔을 때의 대체 경로: 회의가 끝날 때까지 전체 상태를 주기적으로 다시 읽는다.
  const done = meeting?.status === "completed";
  useEffect(() => {
    if (!polling || done) return;
    let stopped = false;
    const tick = () =>
      api
        .get(meetingId)
        .then((m) => {
          if (stopped) return;
          setMeeting(m);
          // 새 자막이 없으면 같은 배열을 유지해 자동 스크롤이 매번 일어나지 않게 한다
          setSubs((prev) => (prev.length === (m.subtitles?.length ?? 0) ? prev : m.subtitles ?? []));
          setSummary(m.live_summary);
          setConnected(true);
        })
        .catch(() => {
          if (!stopped) setConnected(false);
        });
    void tick();
    const id = window.setInterval(() => void tick(), POLL_MS);
    return () => {
      stopped = true;
      window.clearInterval(id);
    };
  }, [polling, done, meetingId]);

  if (!meeting) {
    return <main className="meeting">{err ? <p className="error">{err}</p> : <p className="muted">불러오는 중…</p>}</main>;
  }

  const isLive = meeting.status === "recording" || meeting.status === "failed";
  const showRecorder = role !== "viewer" && isLive;
  const showLive = meeting.status !== "completed";

  return (
    <main className="meeting">
      <div className="meeting-head">
        <button className="ghost" onClick={onBack}>
          ← 목록
        </button>
        <Title meeting={meeting} onSaved={reload} />
        <span className={`badge ${meeting.status}`}>{STATUS_LABEL[meeting.status]}</span>
        <span
          className={`dot ${connected ? "on" : ""}`}
          title={
            connected
              ? polling
                ? `연결됨 (${POLL_MS / 1000}초마다 새로 읽기)`
                : "실시간 연결됨"
              : "연결 끊김 (자동 재연결 중)"
          }
        />
      </div>

      {showRecorder && <RecorderPanel meeting={meeting} env={env} onFinished={reload} compact={role === "recorder"} />}
      {!showRecorder && <PendingFlusher meetingId={meetingId} env={env} />}

      {meeting.status === "processing_final" && (
        <div className="card processing">
          <div className="spinner" />
          <div>
            <strong>최종 회의록 작성 중</strong>
            <p className="muted">{meeting.stage || "대기 중"} — 전체 녹음으로 정밀 전사·화자분리를 합니다. 화면을 닫아도 서버에서 계속 진행됩니다.</p>
          </div>
        </div>
      )}
      {meeting.status === "failed" && (
        <div className="card warn-card">
          <strong>최종 처리 실패</strong>
          <p>{meeting.error}</p>
          <button className="primary" onClick={() => api.finish(meetingId).then(reload).catch((e) => setErr(e.message))}>
            다시 시도
          </button>
        </div>
      )}

      {showLive && (role !== "recorder" || !showRecorder) && <LivePanel subs={subs} summary={summary} big={role === "viewer"} />}
      {showLive && role === "recorder" && showRecorder && <LivePanel subs={subs.slice(-4)} summary={null} big={false} />}

      {meeting.status === "completed" && <MinutesView meeting={meeting} onChanged={reload} />}
      {err && <p className="error">{err}</p>}
    </main>
  );
}

function Title({ meeting, onSaved }: { meeting: Meeting; onSaved: () => void }) {
  const [editing, setEditing] = useState(false);
  const [v, setV] = useState(meeting.title);
  if (!editing)
    return (
      <h1 className="m-title" onClick={() => setEditing(true)} title="눌러서 제목 바꾸기">
        {meeting.title}
      </h1>
    );
  return (
    <form
      className="row"
      onSubmit={(e) => {
        e.preventDefault();
        api.rename(meeting.id, v).then(onSaved).finally(() => setEditing(false));
      }}
    >
      <input autoFocus value={v} onChange={(e) => setV(e.target.value)} onBlur={() => setEditing(false)} />
    </form>
  );
}

function LivePanel({ subs, summary, big }: { subs: Subtitle[]; summary: LiveSummary | null; big: boolean }) {
  const endRef = useRef<HTMLDivElement>(null);
  const boxRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    // 사용자가 위로 스크롤해 읽는 중이면 자동 스크롤하지 않는다
    const box = boxRef.current;
    if (box && box.scrollHeight - box.scrollTop - box.clientHeight < 120) endRef.current?.scrollIntoView({ block: "end" });
  }, [subs]);

  return (
    <div className="live">
      <section className="card subs-card">
        <h2>실시간 자막 <span className="muted small">(초안 — 종료 후 정밀본으로 바뀝니다)</span></h2>
        <div ref={boxRef} className={`subs ${big ? "big" : ""}`}>
          {subs.length === 0 && <p className="muted">말소리가 들어오면 여기에 자막이 표시됩니다.</p>}
          {subs.map((s) => (
            <p key={s.seq}>{s.text}</p>
          ))}
          <div ref={endRef} />
        </div>
      </section>
      {summary !== null || big ? (
        <section className="card summary-card">
          <h2>
            라이브 요약 {summary?.updated_at && <span className="muted small">{summary.updated_at} 갱신</span>}
          </h2>
          {!summary && <p className="muted">약 1분 30초마다 지금까지의 내용을 요약합니다. (요약 LLM이 켜져 있어야 합니다)</p>}
          {summary?.summary && <p>{summary.summary}</p>}
          {!!summary?.topics?.length && (
            <>
              <h3>안건</h3>
              <ul>{summary.topics.map((t, i) => <li key={i}>{t}</li>)}</ul>
            </>
          )}
          {!!summary?.action_items?.length && (
            <>
              <h3>할 일 (초안)</h3>
              <ul>{summary.action_items.map((t, i) => <li key={i}>{t}</li>)}</ul>
            </>
          )}
        </section>
      ) : null}
    </div>
  );
}

/** 뷰어 역할이어도, 이 기기에 못 보낸 녹음 조각이 남아 있으면 자동으로 마저 보낸다 */
function PendingFlusher({ meetingId, env }: { meetingId: string; env: DetectedEnv }) {
  const [left, setLeft] = useState(0);
  useEffect(() => {
    let up: ChunkUploader | null = null;
    chunkStore.pending(meetingId).then((p) => {
      if (!p.length) return;
      setLeft(p.length);
      up = new ChunkUploader(meetingId, recorderOptions(env), { onPending: setLeft });
      up.start();
    });
    return () => up?.stop();
  }, [meetingId, env]);
  if (!left) return null;
  return <div className="card warn-card">이 기기에 못 보낸 녹음 {left}조각을 전송하는 중…</div>;
}

function RecorderPanel({ meeting, env, onFinished, compact }: { meeting: Meeting; env: DetectedEnv; onFinished: () => void; compact: boolean }) {
  const recRef = useRef<ChunkRecorder | null>(null);
  const [recording, setRecording] = useState(false);
  const [level, setLevel] = useState(0);
  const [pending, setPending] = useState(0);
  const [uploaded, setUploaded] = useState(0);
  const [latency, setLatency] = useState<number | null>(null);
  const [online, setOnline] = useState(navigator.onLine);
  const [speakers, setSpeakers] = useState("");
  const [devices, setDevices] = useState<MediaDeviceInfo[]>([]);
  const [deviceId, setDeviceId] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  useEffect(() => {
    chunkStore.pending(meeting.id).then((p) => setPending(p.length));
    if (env.platform === "desktop") {
      navigator.mediaDevices?.enumerateDevices().then((d) => setDevices(d.filter((x) => x.kind === "audioinput")));
    }
    // 화면을 떠나면 녹음을 멈춘다 (청크는 IndexedDB에 남아 다음에 전송됨)
    return () => void recRef.current?.stop();
  }, [meeting.id, env.platform]);

  // 녹음 중 탭/앱을 닫으려 하면 경고
  useEffect(() => {
    if (!recording) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [recording]);

  const start = async () => {
    setErr("");
    setBusy(true);
    try {
      // 이어서 녹음할 때 seq가 겹치지 않도록 서버·로컬의 마지막 번호 다음부터
      const [fresh, local] = await Promise.all([api.get(meeting.id), chunkStore.pending(meeting.id)]);
      const startSeq = Math.max(fresh.max_seq ?? 0, ...local.map((c) => c.seq), 0);
      const rec = new ChunkRecorder(
        meeting.id,
        recorderOptions(env),
        {
          onLevel: setLevel,
          onPending: setPending,
          onOnline: setOnline,
          onUploaded: (_s, ms) => {
            setUploaded((n) => n + 1);
            setLatency(ms);
          },
          onError: setErr,
        },
        startSeq,
        deviceId || undefined,
      );
      await rec.start();
      recRef.current = rec;
      setRecording(true);
    } catch (e) {
      const name = (e as Error).name;
      setErr(
        name === "NotAllowedError"
          ? "마이크 권한이 거부되었습니다. 브라우저 주소창의 권한 설정에서 마이크를 허용해 주세요."
          : `녹음을 시작할 수 없습니다: ${(e as Error).message}`,
      );
    } finally {
      setBusy(false);
    }
  };

  const pause = async () => {
    setBusy(true);
    const left = await recRef.current?.stop();
    recRef.current = null;
    setRecording(false);
    setLevel(0);
    setPending(left ?? 0);
    setBusy(false);
  };

  const finish = async () => {
    setBusy(true);
    setErr("");
    try {
      let left = pending;
      if (recRef.current) {
        left = await recRef.current.stop();
        recRef.current = null;
        setRecording(false);
        setLevel(0);
      } else {
        const up = new ChunkUploader(meeting.id, recorderOptions(env));
        left = await up.flush();
      }
      setPending(left);
      if (left > 0) {
        setErr(`아직 서버로 못 보낸 녹음이 ${left}조각 있습니다. 네트워크가 연결되면 다시 눌러 주세요. (녹음은 이 기기에 안전하게 보관되어 있습니다)`);
        return;
      }
      await api.finish(meeting.id, speakers ? Number(speakers) : undefined);
      onFinished();
    } catch (e) {
      setErr((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className={`card recorder ${compact ? "compact" : ""}`}>
      <div className="rec-row">
        {!recording ? (
          <button className="rec-btn" disabled={busy || !env.supportsRecording || !env.isSecure} onClick={start}>
            <span className="rec-icon" /> {uploaded || pending ? "녹음 이어서" : "녹음 시작"}
          </button>
        ) : (
          <button className="rec-btn on" disabled={busy} onClick={pause}>
            <span className="rec-icon" /> 일시정지
          </button>
        )}
        <div className="meter" aria-label="마이크 입력 크기">
          <div style={{ width: `${Math.round(level * 100)}%` }} />
        </div>
      </div>

      <div className="rec-stats">
        <span className={online ? "" : "bad"}>{online ? "온라인" : "오프라인 — 기기에 저장 중"}</span>
        <span>전송 {uploaded}조각</span>
        <span className={pending > 2 ? "bad" : ""}>대기 {pending}조각</span>
        {latency !== null && <span>업로드 {latency}ms</span>}
      </div>

      {env.platform === "ipad" && recording && (
        <p className="tip">아이패드는 화면이 꺼지거나 다른 앱으로 가면 녹음이 멈출 수 있습니다. 회의 중에는 이 화면을 켜 두세요.</p>
      )}
      {!env.isSecure && <p className="warn">https 주소가 아니라서 마이크를 쓸 수 없습니다.</p>}

      {devices.length > 1 && !recording && (
        <label className="row">
          마이크
          <select value={deviceId} onChange={(e) => setDeviceId(e.target.value)}>
            <option value="">기본 마이크</option>
            {devices.map((d) => (
              <option key={d.deviceId} value={d.deviceId}>
                {d.label || d.deviceId.slice(0, 8)}
              </option>
            ))}
          </select>
        </label>
      )}

      <div className="finish-row">
        <label>
          참석 인원
          <select value={speakers} onChange={(e) => setSpeakers(e.target.value)}>
            <option value="">자동</option>
            {[2, 3, 4, 5, 6, 7, 8].map((n) => (
              <option key={n} value={n}>
                {n}명
              </option>
            ))}
          </select>
        </label>
        <button className="danger" disabled={busy || (!recording && !uploaded && !pending && !meeting.max_seq)} onClick={finish}>
          회의 종료 · 최종 회의록 만들기
        </button>
      </div>
      {err && <p className="error">{err}</p>}
    </section>
  );
}
