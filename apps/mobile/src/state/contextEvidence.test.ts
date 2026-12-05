import { describe, expect, it } from 'vitest';
import { readContextEvidence } from '../../modules/attune-native/contextEvidence';

function signal(overrides: Record<string, unknown> = {}) {
  return {
    status: 'available',
    value: true,
    source: 'calendar_instances',
    observedAtMs: 1_700_000_000_000,
    fresh: true,
    reason: null,
    ...overrides,
  };
}

describe('readContextEvidence', () => {
  it('parses a valid evidence payload', () => {
    const parsed = readContextEvidence({
      capturedAtMs: 1_700_000_000_000,
      freshnessWindowMs: 120_000,
      signals: {
        calendarBusy: signal(),
        headphones: signal({ status: 'unavailable', value: 'unknown', source: 'audio_manager', fresh: false }),
      },
      captureWarnings: ['calendar_read_failed', 7],
    });

    expect(parsed).not.toBeNull();
    expect(parsed?.freshnessWindowMs).toBe(120_000);
    expect(parsed?.signals.calendarBusy.status).toBe('available');
    expect(parsed?.signals.headphones.value).toBe('unknown');
    expect(parsed?.captureWarnings).toEqual(['calendar_read_failed']);
  });

  it('returns null for absent or structurally invalid payloads', () => {
    expect(readContextEvidence(null)).toBeNull();
    expect(readContextEvidence({})).toBeNull();
    expect(readContextEvidence({ capturedAtMs: 1, freshnessWindowMs: 2 })).toBeNull();
    expect(readContextEvidence({ capturedAtMs: 'now', freshnessWindowMs: 2, signals: {} })).toBeNull();
  });

  it('drops signals with an unknown status instead of guessing', () => {
    const parsed = readContextEvidence({
      capturedAtMs: 1,
      freshnessWindowMs: 2,
      signals: {
        calendarBusy: signal(),
        placeDetection: signal({ status: 'maybe' }),
      },
      captureWarnings: [],
    });

    expect(Object.keys(parsed?.signals ?? {})).toEqual(['calendarBusy']);
  });

  it('keeps availability-only values without requiring extra fields', () => {
    const parsed = readContextEvidence({
      capturedAtMs: 1,
      freshnessWindowMs: 2,
      signals: {
        networkIdentifier: { status: 'available', value: true },
      },
      captureWarnings: [],
    });

    expect(parsed?.signals.networkIdentifier).toMatchObject({
      status: 'available',
      value: true,
      source: 'unknown',
      observedAtMs: null,
      fresh: false,
      reason: null,
    });
  });
});
