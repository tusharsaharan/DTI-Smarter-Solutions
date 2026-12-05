/**
 * Pure parser for the additive native context-evidence surface.
 *
 * The native module reports only per-signal availability and freshness. This parser is deliberately
 * dependency-free so it can be unit tested without the Expo native module. It never fabricates a
 * signal: malformed or absent evidence returns null.
 */

export type ContextEvidenceStatus =
  | 'available'
  | 'unavailable'
  | 'stale'
  | 'read_failed'
  | 'not_implemented';

export type NativeContextSignalEvidence = {
  status: ContextEvidenceStatus;
  value: unknown;
  source: string;
  observedAtMs: number | null;
  fresh: boolean;
  reason: string | null;
};

export type NativeContextEvidence = {
  capturedAtMs: number;
  freshnessWindowMs: number;
  signals: Record<string, NativeContextSignalEvidence>;
  captureWarnings: string[];
};

const EVIDENCE_STATUSES = new Set<ContextEvidenceStatus>([
  'available',
  'unavailable',
  'stale',
  'read_failed',
  'not_implemented',
]);

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asSignalEvidence(value: unknown): NativeContextSignalEvidence | null {
  const map = asRecord(value);
  const status = map?.status;
  if (!map || typeof status !== 'string' || !EVIDENCE_STATUSES.has(status as ContextEvidenceStatus)) {
    return null;
  }
  return {
    status: status as ContextEvidenceStatus,
    value: map.value ?? null,
    source: typeof map.source === 'string' ? map.source : 'unknown',
    observedAtMs: typeof map.observedAtMs === 'number' ? map.observedAtMs : null,
    fresh: map.fresh === true,
    reason: typeof map.reason === 'string' ? map.reason : null,
  };
}

/** Parses the additive `evidence` object from observed native context; null when absent/malformed. */
export function readContextEvidence(raw: unknown): NativeContextEvidence | null {
  const map = asRecord(raw);
  if (!map) return null;
  const capturedAtMs = typeof map.capturedAtMs === 'number' ? map.capturedAtMs : Number.NaN;
  const freshnessWindowMs =
    typeof map.freshnessWindowMs === 'number' ? map.freshnessWindowMs : Number.NaN;
  const rawSignals = asRecord(map.signals);
  if (!Number.isFinite(capturedAtMs) || !Number.isFinite(freshnessWindowMs) || !rawSignals) {
    return null;
  }
  const signals: Record<string, NativeContextSignalEvidence> = {};
  for (const [key, value] of Object.entries(rawSignals)) {
    const signal = asSignalEvidence(value);
    if (signal) signals[key] = signal;
  }
  const captureWarnings = Array.isArray(map.captureWarnings)
    ? map.captureWarnings.filter((warning): warning is string => typeof warning === 'string')
    : [];
  return { capturedAtMs, freshnessWindowMs, signals, captureWarnings };
}
