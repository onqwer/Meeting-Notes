import { useMemo, useState } from "react";
import { api, type Meeting } from "../lib/api";
import { renderMarkdown } from "../lib/markdown";

const fmt = (s: number) => `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(Math.floor(s % 60)).padStart(2, "0")}`;

function defaultName(label: string): string {
  const n = Number(label.match(/(\d+)$/)?.[1] ?? 0);
  return `화자${n + 1}`;
}

export function MinutesView({ meeting, onChanged }: { meeting: Meeting; onChanged: () => void }) {
  const utterances = meeting.utterances ?? [];
  const labels = useMemo(() => [...new Set(utterances.map((u) => u.speaker))].sort(), [utterances]);
  const [names, setNames] = useState<Record<string, string>>(meeting.speaker_names ?? {});
  const [saved, setSaved] = useState(true);
  const [copied, setCopied] = useState(false);

  const nameOf = (label: string) => names[label]?.trim() || defaultName(label);
  const applyNames = (text: string) => labels.reduce((t, l) => t.split(l).join(nameOf(l)), text);

  const fullMarkdown = useMemo(() => {
    const date = new Date(meeting.created_at * 1000).toLocaleString("ko-KR");
    const talk = utterances.map((u) => `- **${nameOf(u.speaker)}** (${fmt(u.start)}) ${u.text}`).join("\n");
    return `# ${meeting.title}\n\n- 일시: ${date}\n- 참석: ${labels.map(nameOf).join(", ")}\n\n${applyNames(meeting.minutes ?? "")}\n\n## 화자별 대화록\n\n${talk}\n`;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [meeting, names, utterances, labels]);

  const save = async () => {
    await api.setSpeakers(meeting.id, names);
    setSaved(true);
    onChanged();
  };

  const copy = async () => {
    await navigator.clipboard.writeText(fullMarkdown);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };

  const download = () => {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([fullMarkdown], { type: "text/markdown;charset=utf-8" }));
    a.download = `${meeting.title.replace(/[\\/:*?"<>|]/g, "_")}.md`;
    a.click();
    URL.revokeObjectURL(a.href);
  };

  return (
    <div className="minutes-wrap">
      <section className="card">
        <div className="row spread">
          <h2>최종 회의록</h2>
          <div className="row">
            <button onClick={copy}>{copied ? "복사됨" : "Markdown 복사"}</button>
            <button onClick={download}>.md 저장</button>
          </div>
        </div>
        <article className="minutes" dangerouslySetInnerHTML={{ __html: renderMarkdown(applyNames(meeting.minutes ?? "")) }} />
      </section>

      {labels.length > 0 && (
        <section className="card">
          <h2>화자 이름 정하기</h2>
          <p className="muted">회의록과 대화록의 화자 라벨을 실제 이름으로 바꿉니다.</p>
          <div className="speaker-grid">
            {labels.map((l) => (
              <label key={l}>
                <span className="muted small">{l}</span>
                <input
                  placeholder={defaultName(l)}
                  value={names[l] ?? ""}
                  onChange={(e) => {
                    setNames({ ...names, [l]: e.target.value });
                    setSaved(false);
                  }}
                />
              </label>
            ))}
          </div>
          <button className="primary" disabled={saved} onClick={save}>
            {saved ? "저장됨" : "이름 저장"}
          </button>
        </section>
      )}

      <section className="card">
        <h2>화자별 대화록 <span className="muted small">{utterances.length}개 발화</span></h2>
        {utterances.length === 0 && <p className="muted">인식된 말소리가 없습니다.</p>}
        <ol className="talk">
          {utterances.map((u, i) => (
            <li key={i} className={`spk-${labels.indexOf(u.speaker) % 6}`}>
              <div className="who">
                <b>{nameOf(u.speaker)}</b> <span className="muted small">{fmt(u.start)}</span>
              </div>
              <p>{u.text}</p>
            </li>
          ))}
        </ol>
      </section>
    </div>
  );
}
