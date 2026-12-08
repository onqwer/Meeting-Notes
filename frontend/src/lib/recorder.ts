// 4초 단위 청크 녹음기.
// 청크마다 MediaRecorder를 새로 만들어(stop → start) 각 조각이 헤더가 있는 완전한 파일이 되게 한다.
// (Safari는 timeslice 조각이 단독 재생 불가인 경우가 있어 이 방식이 안전하다.)
// 모든 청크는 먼저 IndexedDB에 저장한 뒤 업로드하고, 실패하면 남겨 두었다가 재전송한다.
import { api, authHeaders } from "./api";
import { chunkStore, type StoredChunk } from "./chunkStore";
import type { RecorderOptions } from "./env";

export interface RecorderEvents {
  onPending?: (count: number) => void;
  onUploaded?: (seq: number, ms: number) => void;
  onLevel?: (level: number) => void; // 0~1 마이크 입력 크기
  onError?: (msg: string) => void;
  onOnline?: (online: boolean) => void;
}

const MIME_CANDIDATES = ["audio/webm;codecs=opus", "audio/mp4", "audio/webm", "audio/aac"];

function pickMime(): string {
  return MIME_CANDIDATES.find((m) => MediaRecorder.isTypeSupported(m)) ?? "";
}

function extFor(mime: string): string {
  if (/mp4|aac/.test(mime)) return "m4a";
  if (/ogg/.test(mime)) return "ogg";
  return "webm";
}

function timeoutSignal(ms: number): AbortSignal {
  if ("timeout" in AbortSignal) return AbortSignal.timeout(ms);
  const c = new AbortController();
  setTimeout(() => c.abort(), ms);
  return c.signal;
}

/** 한 청크 업로드. true = 서버가 받았거나(중복 포함) 다시 보내도 소용없는 청크 */
async function uploadOne(c: StoredChunk, timeoutMs: number): Promise<boolean> {
  const fd = new FormData();
  fd.append("seq", String(c.seq));
  fd.append("file", c.blob, `chunk_${c.seq}.${extFor(c.mime)}`);
  const res = await fetch(api.chunkUrl(c.meetingId), {
    method: "POST",
    body: fd,
    headers: authHeaders(),
    signal: timeoutSignal(timeoutMs),
  });
  if (res.status === 401) return false; // 비밀번호 문제: 청크는 버리지 않고 보관
  if (res.ok) return true;
  // 400/404/413 등은 재시도해도 같은 결과 → 버린다. 408/429/5xx는 재시도
  return res.status >= 400 && res.status < 500 && res.status !== 408 && res.status !== 429 && res.status !== 401;
}

/** 녹음기와 별개로, 특정 회의의 남은 청크를 순서대로 보내는 동기화기 */
export class ChunkUploader {
  private timer: number | null = null;

  constructor(
    private meetingId: string,
    private opts: Pick<RecorderOptions, "uploadTimeoutMs" | "retryMs">,
    private ev: RecorderEvents = {},
  ) {}

  private onOnline = () => {
    this.ev.onOnline?.(true);
    void this.flush();
  };
  private onOffline = () => this.ev.onOnline?.(false);

  start(): void {
    window.addEventListener("online", this.onOnline);
    window.addEventListener("offline", this.onOffline);
    this.timer = window.setInterval(() => void this.flush(), this.opts.retryMs);
    void this.flush();
  }

  stop(): void {
    window.removeEventListener("online", this.onOnline);
    window.removeEventListener("offline", this.onOffline);
    if (this.timer !== null) clearInterval(this.timer);
    this.timer = null;
  }

  private current: Promise<number> | null = null;

  /** 남은 청크를 순서대로 보내고 남은 개수를 반환. 진행 중이면 끝난 뒤 한 번 더 돈다. */
  flush(): Promise<number> {
    if (this.current) return this.current.then(() => this.flush());
    this.current = this.flushOnce().finally(() => (this.current = null));
    return this.current;
  }

  private async flushOnce(): Promise<number> {

    try {
      const pending = await chunkStore.pending(this.meetingId);
      for (const c of pending) {
        const t0 = performance.now();
        let ok = false;
        try {
          ok = await uploadOne(c, this.opts.uploadTimeoutMs);
        } catch {
          ok = false; // 타임아웃·네트워크 끊김
        }
        if (!ok) {
          await chunkStore.bumpRetry(c.id);
          break; // 순서 유지를 위해 이번 회차는 중단
        }
        await chunkStore.remove(c.id);
        this.ev.onUploaded?.(c.seq, Math.round(performance.now() - t0));
      }
      const left = (await chunkStore.pending(this.meetingId)).length;
      this.ev.onPending?.(left);
      return left;
    } finally {

    }
  }
}

export class ChunkRecorder {
  private stream: MediaStream | null = null;
  private recorder: MediaRecorder | null = null;
  private timer: number | null = null;
  private stopping = false;
  private seq = 0;
  private mime = "";
  private wakeLock: WakeLockSentinel | null = null;
  private audioCtx: AudioContext | null = null;
  private levelTimer: number | null = null;
  private lastStop: Promise<void> = Promise.resolve();
  readonly uploader: ChunkUploader;

  constructor(
    private meetingId: string,
    private opts: RecorderOptions,
    private ev: RecorderEvents = {},
    startSeq = 0,
    private deviceId?: string,
  ) {
    this.seq = startSeq;
    this.uploader = new ChunkUploader(meetingId, opts, ev);
  }

  get mimeType(): string {
    return this.mime;
  }

  async start(): Promise<void> {
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        deviceId: this.deviceId ? { exact: this.deviceId } : undefined,
        channelCount: 1,
        echoCancellation: true,
        noiseSuppression: true, // 키보드 타건음·배경 소음 억제
        autoGainControl: true,
      },
      video: false,
    });
    this.mime = pickMime();
    this.stopping = false;
    this.startLevelMeter();
    await this.acquireWakeLock();
    document.addEventListener("visibilitychange", this.onVisibility);
    this.uploader.start();
    this.nextSegment();
  }

  private onVisibility = () => {
    // 화면이 다시 보이면 Wake Lock이 풀려 있으므로 다시 잡는다
    if (document.visibilityState === "visible" && !this.stopping) void this.acquireWakeLock();
  };

  private async acquireWakeLock(): Promise<void> {
    if (!this.opts.useWakeLock || !("wakeLock" in navigator)) return;
    try {
      this.wakeLock = await navigator.wakeLock.request("screen");
    } catch {
      /* 배터리 절약 모드 등으로 거부될 수 있음 */
    }
  }

  private nextSegment(): void {
    if (this.stopping || !this.stream) return;
    const rec = new MediaRecorder(this.stream, {
      ...(this.mime ? { mimeType: this.mime } : {}),
      audioBitsPerSecond: this.opts.audioBitsPerSecond,
    });
    const parts: Blob[] = [];
    const seq = ++this.seq;
    let resolveStop!: () => void;
    this.lastStop = new Promise((r) => (resolveStop = r));

    rec.ondataavailable = (e) => {
      if (e.data.size > 0) parts.push(e.data);
    };
    rec.onstop = () => {
      const mime = rec.mimeType || this.mime || "audio/mp4";
      const blob = new Blob(parts, { type: mime });
      if (!this.stopping) this.nextSegment(); // 공백을 줄이려고 저장보다 먼저 다음 녹음을 시작
      void (async () => {
        if (blob.size > 0) {
          await chunkStore.save({
            id: `${this.meetingId}_${seq}`,
            meetingId: this.meetingId,
            seq,
            mime,
            blob,
            status: "pending",
            retries: 0,
            createdAt: Date.now(),
          });
          void this.uploader.flush();
        }
        resolveStop();
      })();
    };
    rec.onerror = () => this.ev.onError?.("녹음 장치 오류가 발생했습니다.");

    this.recorder = rec;
    rec.start();
    this.timer = window.setTimeout(() => rec.state === "recording" && rec.stop(), this.opts.chunkMs);
  }

  private startLevelMeter(): void {
    if (!this.stream || !this.ev.onLevel) return;
    try {
      this.audioCtx = new AudioContext();
      const analyser = this.audioCtx.createAnalyser();
      analyser.fftSize = 512;
      this.audioCtx.createMediaStreamSource(this.stream).connect(analyser);
      const buf = new Uint8Array(analyser.fftSize);
      this.levelTimer = window.setInterval(() => {
        analyser.getByteTimeDomainData(buf);
        let sum = 0;
        for (const v of buf) sum += ((v - 128) / 128) ** 2;
        this.ev.onLevel?.(Math.min(1, Math.sqrt(sum / buf.length) * 4));
      }, 120);
    } catch {
      /* 미터는 부가 기능 */
    }
  }

  /** 녹음을 멈추고 마지막 청크까지 IndexedDB에 저장한 뒤, 남은 청크 수를 반환 */
  async stop(): Promise<number> {
    this.stopping = true;
    if (this.timer !== null) clearTimeout(this.timer);
    if (this.recorder?.state === "recording") this.recorder.stop();
    await this.lastStop;
    this.stream?.getTracks().forEach((t) => t.stop());
    this.stream = null;
    if (this.levelTimer !== null) clearInterval(this.levelTimer);
    void this.audioCtx?.close();
    document.removeEventListener("visibilitychange", this.onVisibility);
    await this.wakeLock?.release().catch(() => undefined);
    this.wakeLock = null;
    this.uploader.stop();
    return this.uploader.flush();
  }

  get lastSeq(): number {
    return this.seq;
  }
}
