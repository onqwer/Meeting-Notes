// 실행 기기·네트워크를 먼저 인식하고 기본 역할과 녹음 옵션을 정한다.
export type Platform = "fold" | "ipad" | "desktop" | "other";
export type Role = "recorder" | "viewer" | "hybrid";

export interface DetectedEnv {
  platform: Platform;
  platformLabel: string;
  connection: string; // wifi | cellular | 4g | unknown ...
  isCellular: boolean;
  supportsWakeLock: boolean;
  supportsRecording: boolean;
  isSecure: boolean; // 마이크는 https 또는 localhost에서만 동작
}

export interface RecorderOptions {
  chunkMs: number;
  uploadTimeoutMs: number;
  retryMs: number;
  audioBitsPerSecond: number;
  useWakeLock: boolean;
}

export function detectEnv(): DetectedEnv {
  const ua = navigator.userAgent;
  const isIPad = /iPad/i.test(ua) || (/Macintosh/i.test(ua) && navigator.maxTouchPoints > 1);
  const isAndroid = /Android/i.test(ua);
  const platform: Platform = isIPad ? "ipad" : isAndroid ? "fold" : /Windows|Macintosh|Linux|CrOS/i.test(ua) ? "desktop" : "other";
  const conn = (navigator as Navigator & { connection?: { type?: string; effectiveType?: string } }).connection;
  const connection = conn?.type ?? conn?.effectiveType ?? "unknown";
  return {
    platform,
    platformLabel: { fold: "안드로이드 (폴드)", ipad: "아이패드", desktop: "PC (그램)", other: "기타 기기" }[platform],
    connection,
    isCellular: conn?.type === "cellular" || (isAndroid && conn?.type !== "wifi"),
    supportsWakeLock: "wakeLock" in navigator,
    supportsRecording: typeof MediaRecorder !== "undefined" && !!navigator.mediaDevices?.getUserMedia,
    isSecure: window.isSecureContext,
  };
}

/** 기본 역할: 폴드=녹음기, PC=단독(녹음+자막), 아이패드=뷰어(폴드가 없을 때 녹음기로 전환) */
export function defaultRole(env: DetectedEnv): Role {
  if (env.platform === "fold") return "recorder";
  if (env.platform === "ipad") return "viewer";
  return "hybrid";
}

export function recorderOptions(env: DetectedEnv): RecorderOptions {
  // LTE 3Mbps 기준: 4초 청크 × 32kbps ≈ 16KB → 업로드 0.1~0.3초
  return {
    chunkMs: 4000,
    uploadTimeoutMs: 5000,
    retryMs: 3000,
    audioBitsPerSecond: env.isCellular ? 32000 : 48000,
    useWakeLock: env.supportsWakeLock,
  };
}

export const ROLE_LABEL: Record<Role, string> = {
  recorder: "녹음기",
  viewer: "자막·회의록 보기",
  hybrid: "녹음 + 자막 (단독)",
};
