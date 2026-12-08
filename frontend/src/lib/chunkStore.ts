// IndexedDB 오프라인 청크 저장소: 네트워크가 끊겨도 녹음 조각을 잃지 않는다.
export interface StoredChunk {
  id: string; // `${meetingId}_${seq}`
  meetingId: string;
  seq: number;
  mime: string;
  blob: Blob;
  status: "pending" | "uploaded";
  retries: number;
  createdAt: number;
}

const DB_NAME = "meeting-notes";
const STORE = "chunks";

let dbPromise: Promise<IDBDatabase> | null = null;

function openDb(): Promise<IDBDatabase> {
  dbPromise ??= new Promise((resolve, reject) => {
    const r = indexedDB.open(DB_NAME, 1);
    r.onupgradeneeded = () => {
      const s = r.result.createObjectStore(STORE, { keyPath: "id" });
      s.createIndex("by_meeting_status", ["meetingId", "status"]);
      s.createIndex("by_status", "status");
    };
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
  return dbPromise;
}

function tx<T>(mode: IDBTransactionMode, fn: (s: IDBObjectStore) => IDBRequest<T> | void): Promise<T | undefined> {
  return openDb().then(
    (db) =>
      new Promise((resolve, reject) => {
        const t = db.transaction(STORE, mode);
        const req = fn(t.objectStore(STORE));
        t.oncomplete = () => resolve(req ? req.result : undefined);
        t.onerror = () => reject(t.error);
        t.onabort = () => reject(t.error);
      }),
  );
}

export const chunkStore = {
  save: (c: StoredChunk) => tx("readwrite", (s) => s.put(c)).then(() => undefined),

  async pending(meetingId: string): Promise<StoredChunk[]> {
    const list = (await tx<StoredChunk[]>("readonly", (s) =>
      s.index("by_meeting_status").getAll([meetingId, "pending"]),
    )) ?? [];
    return list.sort((a, b) => a.seq - b.seq);
  },

  /** 앱을 다시 열었을 때 이전에 못 보낸 청크가 있는 회의 목록 */
  async pendingMeetings(): Promise<Record<string, number>> {
    const list = (await tx<StoredChunk[]>("readonly", (s) => s.index("by_status").getAll("pending"))) ?? [];
    return list.reduce<Record<string, number>>((acc, c) => ({ ...acc, [c.meetingId]: (acc[c.meetingId] ?? 0) + 1 }), {});
  },

  /** 업로드 성공한 청크는 용량 절약을 위해 바로 지운다 (서버에 원본이 있음) */
  remove: (id: string) => tx("readwrite", (s) => s.delete(id)).then(() => undefined),

  async bumpRetry(id: string): Promise<void> {
    const db = await openDb();
    await new Promise<void>((resolve, reject) => {
      const t = db.transaction(STORE, "readwrite");
      const s = t.objectStore(STORE);
      const g = s.get(id);
      g.onsuccess = () => {
        if (g.result) s.put({ ...g.result, retries: g.result.retries + 1 });
      };
      t.oncomplete = () => resolve();
      t.onerror = () => reject(t.error);
    });
  },
};
