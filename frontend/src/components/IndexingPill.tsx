import { useRef, useState } from "react";
import { Link } from "react-router-dom";

import { libraryStatus } from "../api/client";
import { useProgressAuthRejected } from "./ProgressSocketProvider";
import { useProgressSocket, type ProgressMsg } from "../hooks/useProgressSocket";
import { STAGE_LABELS } from "../lib/eta";

/** Stages that end an indexing run — its pill hides on any of them. */
const END_STAGES = new Set(["done", "cancelled"]);

/** Labels for media jobs (video edits, exports). */
const MEDIA_LABELS: Record<string, string> = {
  export: "Exporting video",
  proxy: "Preparing video",
  audio: "Reading audio",
};

type Slots = Record<string, ProgressMsg>;

/** One slot per job kind, so a video export does not take over the indexing pill. */
function kindOf(m: ProgressMsg): string {
  if (m.kind) return m.kind;
  if (m.stage === "models") return "models";
  return "index";
}

function pillLabel(kind: string, msg: ProgressMsg): { label: string; blurb: string; pct: number | null } {
  const pct =
    msg.total > 0 ? Math.min(100, Math.round((msg.current / msg.total) * 100)) : null;
  if (kind === "media") {
    const blurb = MEDIA_LABELS[msg.job ?? ""] ?? "Working on video";
    return { blurb, pct, label: pct === null ? blurb : `${blurb} · ${pct}%` };
  }
  const blurb = STAGE_LABELS[msg.stage] ?? msg.message ?? "Working";
  // A models download is not indexing — name it for what it is.
  const label = kind === "models" || pct === null ? blurb : `Indexing · ${pct}%`;
  return { blurb, pct, label };
}

/**
 * Global "something is indexing" pill in the rail. It listens on the shared
 * `/ws/progress` socket, so it appears on every page as soon as a run starts
 * and disappears when the run finishes, is cancelled, or was never running.
 */
export default function IndexingPill() {
  const authRejected = useProgressAuthRejected();
  const [slots, setSlots] = useState<Slots>({});
  const slotsRef = useRef<Slots>({});
  slotsRef.current = slots;

  const setSlot = (kind: string, m: ProgressMsg | null) =>
    setSlots((prev) => {
      if (!m) {
        if (!(kind in prev)) return prev;
        const next = { ...prev };
        delete next[kind];
        return next;
      }
      return { ...prev, [kind]: m };
    });

  useProgressSocket(
    (m) => {
      if (m.type === "watch" || m.stage === "watch" || !m.stage) return;
      const kind = kindOf(m);
      const ended = Boolean(m.final) || (kind === "index" && END_STAGES.has(m.stage));
      setSlot(kind, ended ? null : m);
    },
    {
      // The progress bus has no replay, so a reconnect (or a first connect
      // after the run started or ended) can miss both the first and the
      // terminal frame. Spec B4: reconcile the indexing slot against
      // /api/libraries/status on every open, in both directions — clear a pill
      // whose run has finished, and *show* one for a run that started while
      // the socket was down. Model downloads and media jobs are not indexing
      // runs; status can't speak to them, so their slots are left alone.
      onOpen: () => {
        libraryStatus()
          .then((st) => {
            if (st.indexing) {
              // Only synthesise when no frame has been seen; a real frame
              // carries the live stage and counts and must win.
              if (!slotsRef.current.index) {
                setSlot("index", { stage: "index", current: 0, total: 0 });
              }
            } else {
              setSlot("index", null);
            }
          })
          .catch(() => {});
      },
    },
  );

  // The server closed the progress socket with 4401: this browser has no LAN
  // session. Retrying can only fail the same way, so say what to do instead.
  if (authRejected) {
    return (
      <span
        className="indexing-pill is-auth"
        title="This device is not signed in. Open the LAN link Selects printed on the host machine — the one ending in ?token=… — to get access."
      >
        <span className="indexing-pill-dot" aria-hidden="true" />
        <span className="indexing-pill-label">Sign in with the LAN link</span>
      </span>
    );
  }

  const active = Object.entries(slots);
  if (!active.length) return null;

  return (
    <>
      {active.map(([kind, msg]) => {
        const { label, blurb, pct } = pillLabel(kind, msg);
        return (
          <Link
            key={kind}
            to="/libraries"
            className="indexing-pill"
            title={`${blurb}${pct !== null ? ` — ${msg.current} of ${msg.total}` : ""}`}
          >
            <span className="indexing-pill-dot" aria-hidden="true" />
            <span className="indexing-pill-label">{label}</span>
          </Link>
        );
      })}
    </>
  );
}
