export type MeetingStatus = "recording" | "processing_final" | "completed" | "failed";

export const STATUS_LABEL: Record<MeetingStatus, string> = {
  recording: "진행 중",
  processing_final: "회의록 작성 중",
  completed: "완료",
  failed: "실패",
};

export interface LiveSummary {
  summary?: string;
  topics?: string[];
  action_items?: string[];
  updated_at?: string;
}

export interface Utterance {
  speaker: string;
  start: number;
  end: number;
  text: string;
}

export interface Subtitle {
  seq: number;
  text: string;
}

export interface Meeting {
  id: string;
  code: string;
  title: string;
  status: MeetingStatus;
  stage: string;
  created_at: number;
  live_summary: LiveSummary | null;
  utterances: Utterance[] | null;
  minutes: string | null;
  speaker_names: Record<string, string> | null;
  error: string | null;
  subtitles?: Subtitle[];
  max_seq?: number;
}

export interface Health {
  stt: { device?: string; model?: string; loading?: boolean };
  llm: { available: boolean; model?: string; reason?: string };
  diarization: { available: boolean; reason?: string; note?: string };
}

async function req<T>(path: string, init?: RequestInit): Promise<T> {
  if (isStaticHost() && !serverBase()) throw new Error("서버 주소를 먼저 입력해 주세요.");
  const headers = { ...(init?.headers as Record<string, string> | undefined), ...authHeaders() };
  const res = await fetch(serverBase() + path, { ...init, headers });
  if (res.status === 401) {
    window.dispatchEvent(new Event("auth-required"));
    throw new Error("비밀번호가 틀렸거나 바뀌었습니다. 다시 입력해 주세요.");
  }
  if (!res.ok) {
    let detail = `${res.status}`;
    try {
      detail = (await res.json()).detail ?? detail;
    } catch {
      /* 본문 없음 */
    }
    throw new Error(detail);
  }
  return res.json() as Promise<T>;
}

const json = (body: unknown): RequestInit => ({
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify(body),
});

export const api = {
  health: () => req<Health>("/api/health"),
  list: () => req<Meeting[]>("/api/meetings"),
  create: (title: string) => req<Meeting>("/api/meetings", { method: "POST", ...json({ title }) }),
  get: (id: string) => req<Meeting>(`/api/meetings/${encodeURIComponent(id)}`),
  byCode: (code: string) => req<Meeting>(`/api/meetings/by-code/${encodeURIComponent(code)}`),
  finish: (id: string, numSpeakers?: number) =>
    req<{ status: MeetingStatus }>(`/api/meetings/${encodeURIComponent(id)}/finish`, {
      method: "POST",
      ...json({ num_speakers: numSpeakers ?? null }),
    }),
  setSpeakers: (id: string, names: Record<string, string>) =>
    req(`/api/meetings/${encodeURIComponent(id)}/speakers`, { method: "PUT", ...json({ names }) }),
  rename: (id: string, title: string) =>
    req(`/api/meetings/${encodeURIComponent(id)}/title`, { method: "PUT", ...json({ title }) }),
  upload: (file: File, title: string) => {
    const fd = new FormData();
    fd.append("file", file);
    fd.append("title", title);
    return req<Meeting>("/api/upload", { method: "POST", body: fd });
  },
  // EventSource는 헤더를 못 붙여서 비밀번호를 쿼리로 보낸다
  streamUrl: (id: string) =>
    `${serverBase()}/api/meetings/${encodeURIComponent(id)}/stream?key=${encodeURIComponent(savedKey())}`,
  chunkUrl: (id: string) => `${serverBase()}/api/meetings/${encodeURIComponent(id)}/chunks`,
};

// ---- 서버 주소 ----
// PC에서 서버가 직접 서비스하는 경우(localhost:8000, 터널 주소)는 같은 주소를 쓰고,
// GitHub Pages처럼 화면만 따로 올라간 경우에는 사용자가 입력한 서버 주소(https 터널)를 쓴다.
const SERVER_KEY = "meeting-notes.server";
const PASSWORD_KEY = "meeting-notes.password";

export function savedKey(): string {
  try {
    return localStorage.getItem(PASSWORD_KEY) ?? "";
  } catch {
    return "";
  }
}

export function setKey(key: string): void {
  try {
    localStorage.setItem(PASSWORD_KEY, key);
  } catch {
    /* 저장 불가 */
  }
}

export const authHeaders = (): Record<string, string> => (savedKey() ? { "X-Access-Key": savedKey() } : {});

export const isStaticHost = () => location.hostname.endsWith("github.io");

export function savedServer(): string {
  try {
    return localStorage.getItem(SERVER_KEY) ?? "";
  } catch {
    return "";
  }
}

export function serverBase(): string {
  return savedServer().replace(/\/+$/, "");
}

export function normalizeServer(input: string): string {
  let v = input.trim().replace(/\/+$/, "").replace(/\/api$/, "");
  if (v && !/^https?:\/\//i.test(v)) v = `https://${v}`;
  return v;
}

export function setServer(url: string): void {
  try {
    if (url) localStorage.setItem(SERVER_KEY, url);
    else localStorage.removeItem(SERVER_KEY);
  } catch {
    /* 사생활 보호 모드: 이번 세션 동안만 유지되지 않음 */
  }
}

/** 서버 주소가 맞는지 /api/health로 확인 */
export async function testServer(base: string, key: string): Promise<Health> {
  const res = await fetch(`${base}/api/health`, {
    headers: key ? { "X-Access-Key": key } : {},
    signal: AbortSignal.timeout?.(8000),
  });
  if (res.status === 401) throw new Error("비밀번호가 틀렸습니다.");
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`);
  return res.json();
}
