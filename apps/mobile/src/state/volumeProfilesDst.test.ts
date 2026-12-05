import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { resolveVolumeProfile } from './volumeProfiles';
import type { VolumeProfile } from './types';

// The suite runs in its own Vitest fork; pin the zone so DST cases are deterministic.
const originalTZ = process.env.TZ;

beforeAll(() => {
  process.env.TZ = 'America/New_York';
});

afterAll(() => {
  if (originalTZ === undefined) delete process.env.TZ;
  else process.env.TZ = originalTZ;
});

/** UTC instant from 1-based month. */
const utc = (year: number, month: number, day: number, hour: number, minute: number) =>
  Date.UTC(year, month - 1, day, hour, minute, 0, 0);

const profile = (overrides: Partial<VolumeProfile> = {}): VolumeProfile => ({
  id: 'p1',
  name: 'DST',
  targetVolumeFraction: 0.4,
  enabled: true,
  weekdays: [7],
  startMinute: 9 * 60,
  endMinute: 10 * 60,
  priority: 0,
  ...overrides,
});

function expectContains(profiles: VolumeProfile[], at: Date) {
  const active = resolveVolumeProfile(profiles, at);
  expect(active).not.toBeNull();
  if (!active) return null;
  expect(active.startAt).toBeLessThanOrEqual(at.getTime());
  expect(at.getTime()).toBeLessThan(active.endAt);
  return active;
}

describe('spring-forward gaps (America/New_York, 2026-03-08)', () => {
  // 02:00 EST jumps to 03:00 EDT. The transition instant is 07:00 UTC.

  it('clamps a nonexistent start time to the transition instant', () => {
    const scheduled = [profile({ startMinute: 2 * 60 + 30, endMinute: 4 * 60 })];
    const at = new Date(utc(2026, 3, 8, 7, 0));
    const active = expectContains(scheduled, at);
    expect(active?.startAt).toBe(utc(2026, 3, 8, 7, 0));
    expect(active?.endAt).toBe(utc(2026, 3, 8, 8, 0));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 7, 29)))).not.toBeNull();
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 8, 0)))).toBeNull();
  });

  it('clamps a nonexistent end time to the transition instant', () => {
    const scheduled = [profile({ startMinute: 1 * 60, endMinute: 2 * 60 + 30 })];
    const active = expectContains(scheduled, new Date(utc(2026, 3, 8, 6, 30)));
    expect(active?.startAt).toBe(utc(2026, 3, 8, 6, 0));
    expect(active?.endAt).toBe(utc(2026, 3, 8, 7, 0));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 6, 59)))).not.toBeNull();
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 7, 0)))).toBeNull();
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 7, 30)))).toBeNull();
  });

  it('collapses a window wholly inside the gap', () => {
    const scheduled = [profile({ startMinute: 2 * 60 + 10, endMinute: 2 * 60 + 20 })];
    for (const minute of [0, 10, 20, 30, 40, 50, 59]) {
      expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 7, minute)))).toBeNull();
    }
  });

  it('keeps overnight weekday ownership across the gap', () => {
    // Saturday 2026-03-07 22:00 EST until Sunday 02:00, which does not exist.
    const scheduled = [profile({ weekdays: [6], startMinute: 22 * 60, endMinute: 2 * 60 })];
    const active = expectContains(scheduled, new Date(utc(2026, 3, 8, 6, 30)));
    expect(active?.startAt).toBe(utc(2026, 3, 8, 3, 0));
    expect(active?.endAt).toBe(utc(2026, 3, 8, 7, 0));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 3, 8, 7, 0)))).toBeNull();
  });
});

describe('fall-back overlaps (America/New_York, 2026-11-01)', () => {
  // 02:00 EDT falls back to 01:00 EST. 01:00-01:59 happens twice.

  it('resolves an ambiguous boundary to its first occurrence', () => {
    const scheduled = [profile({ startMinute: 1 * 60 + 30, endMinute: 1 * 60 + 45 })];
    const active = expectContains(scheduled, new Date(utc(2026, 11, 1, 5, 30)));
    expect(active?.startAt).toBe(utc(2026, 11, 1, 5, 30));
    expect(active?.endAt).toBe(utc(2026, 11, 1, 5, 45));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 5, 40)))).not.toBeNull();
    // Second 01:30 (EST) is outside the first-occurrence window.
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 6, 30)))).toBeNull();
  });

  it('lets an unambiguous end cover both occurrences', () => {
    const scheduled = [profile({ startMinute: 1 * 60, endMinute: 2 * 60 })];
    const active = expectContains(scheduled, new Date(utc(2026, 11, 1, 5, 0)));
    expect(active?.startAt).toBe(utc(2026, 11, 1, 5, 0));
    expect(active?.endAt).toBe(utc(2026, 11, 1, 7, 0));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 5, 30)))).not.toBeNull();
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 6, 30)))).not.toBeNull();
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 7, 0)))).toBeNull();
  });

  it('keeps overnight weekday ownership across the overlap', () => {
    // Saturday 2026-10-31 22:00 EDT until Sunday 01:30, resolved to the first 01:30.
    const scheduled = [profile({ weekdays: [6], startMinute: 22 * 60, endMinute: 1 * 60 + 30 })];
    const active = expectContains(scheduled, new Date(utc(2026, 11, 1, 5, 0)));
    expect(active?.startAt).toBe(utc(2026, 11, 1, 2, 0));
    expect(active?.endAt).toBe(utc(2026, 11, 1, 5, 30));
    expect(resolveVolumeProfile(scheduled, new Date(utc(2026, 11, 1, 6, 0)))).toBeNull();
  });
});

describe('resolved-window invariant', () => {
  it('contains the supplied instant for every active window around a transition', () => {
    const scheduled = [
      profile({ id: 'a', startMinute: 1 * 60, endMinute: 4 * 60 }),
      profile({ id: 'b', startMinute: 2 * 60 + 10, endMinute: 2 * 60 + 20 }),
      profile({ id: 'c', weekdays: [6], startMinute: 22 * 60, endMinute: 3 * 60 }),
    ];
    for (const dayStart of [utc(2026, 3, 8, 0, 0), utc(2026, 11, 1, 0, 0)]) {
      for (let minute = 0; minute < 24 * 60; minute += 7) {
        const at = new Date(dayStart + minute * 60_000);
        const active = resolveVolumeProfile(scheduled, at);
        if (!active) continue;
        expect(active.startAt).toBeLessThanOrEqual(at.getTime());
        expect(at.getTime()).toBeLessThan(active.endAt);
      }
    }
  });
});
