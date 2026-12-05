import { beforeEach, describe, expect, it } from 'vitest';
import { getState, initialState, setState } from './store';
import type { VolumeProfile } from './types';
import {
  MAX_VOLUME_PROFILES,
  decodeVolumeProfiles,
  encodeVolumeProfiles,
  formatMinute,
  newVolumeProfileId,
  normalizeVolumeProfile,
  parseMinute,
  profileWindowLabel,
  resolveVolumeProfile,
  sanitizeVolumeProfiles,
  validateVolumeProfile,
  validateVolumeProfiles,
  weekdaySummary,
} from './volumeProfiles';
import { removeVolumeProfile, setVolumeProfileEnabled, upsertVolumeProfile } from './volumeProfileActions';

const profile = (overrides: Partial<VolumeProfile> = {}): VolumeProfile => ({
  id: 'p1',
  name: 'Morning',
  targetVolumeFraction: 0.4,
  enabled: true,
  weekdays: [1],
  startMinute: 9 * 60,
  endMinute: 10 * 60,
  priority: 0,
  ...overrides,
});

/** Monday 5 January 2026. */
const at = (day: number, hour: number, minute = 0, second = 0) => new Date(2026, 0, day, hour, minute, second, 0);

beforeEach(() => {
  setState({ ...initialState });
});

describe('volume profile validation', () => {
  it('accepts a complete profile', () => {
    expect(validateVolumeProfile(profile())).toBeNull();
  });

  it('rejects malformed ids', () => {
    expect(validateVolumeProfile(profile({ id: '' }))).toBe('invalid_id');
    expect(validateVolumeProfile(profile({ id: 'has space' }))).toBe('invalid_id');
    expect(validateVolumeProfile(profile({ id: 'x'.repeat(65) }))).toBe('invalid_id');
  });

  it('rejects blank or oversized names', () => {
    expect(validateVolumeProfile(profile({ name: '   ' }))).toBe('invalid_name');
    expect(validateVolumeProfile(profile({ name: 'x'.repeat(61) }))).toBe('invalid_name');
  });

  it('bounds the target volume to the device range', () => {
    expect(validateVolumeProfile(profile({ targetVolumeFraction: -0.01 }))).toBe('invalid_target_volume');
    expect(validateVolumeProfile(profile({ targetVolumeFraction: 1.01 }))).toBe('invalid_target_volume');
    expect(validateVolumeProfile(profile({ targetVolumeFraction: Number.NaN }))).toBe('invalid_target_volume');
  });

  it('requires at least one distinct valid weekday', () => {
    expect(validateVolumeProfile(profile({ weekdays: [] }))).toBe('invalid_weekdays');
    expect(validateVolumeProfile(profile({ weekdays: [1, 1] }))).toBe('invalid_weekdays');
    expect(validateVolumeProfile(profile({ weekdays: [0] }))).toBe('invalid_weekdays');
    expect(validateVolumeProfile(profile({ weekdays: [8] }))).toBe('invalid_weekdays');
  });

  it('rejects equal or out-of-range times', () => {
    expect(validateVolumeProfile(profile({ startMinute: 600, endMinute: 600 }))).toBe('invalid_time');
    expect(validateVolumeProfile(profile({ startMinute: -1 }))).toBe('invalid_time');
    expect(validateVolumeProfile(profile({ endMinute: 1440 }))).toBe('invalid_time');
    expect(validateVolumeProfile(profile({ startMinute: 90.5 }))).toBe('invalid_time');
  });

  it('bounds priority to whole numbers 0 to 10', () => {
    expect(validateVolumeProfile(profile({ priority: -1 }))).toBe('invalid_priority');
    expect(validateVolumeProfile(profile({ priority: 11 }))).toBe('invalid_priority');
    expect(validateVolumeProfile(profile({ priority: 1.5 }))).toBe('invalid_priority');
  });

  it('rejects duplicate ids and overflow in a list', () => {
    expect(validateVolumeProfiles([profile(), profile()])).toBe('duplicate_profile_id');
    const many = Array.from({ length: MAX_VOLUME_PROFILES + 1 }, (_, i) => profile({ id: `p${i}` }));
    expect(validateVolumeProfiles(many)).toBe('too_many_profiles');
  });

  it('normalises name, weekdays and target', () => {
    expect(normalizeVolumeProfile(profile({ name: '  Study  ', weekdays: [3, 1, 3], targetVolumeFraction: 0.556 })))
      .toEqual(profile({ name: 'Study', weekdays: [1, 3], targetVolumeFraction: 0.56 }));
  });
});

describe('time helpers', () => {
  it('formats minutes after midnight', () => {
    expect(formatMinute(0)).toBe('00:00');
    expect(formatMinute(9 * 60 + 5)).toBe('09:05');
    expect(formatMinute(23 * 60 + 59)).toBe('23:59');
  });

  it('parses 24-hour input and rejects the rest', () => {
    expect(parseMinute('09:30')).toBe(570);
    expect(parseMinute('9:30')).toBe(570);
    expect(parseMinute(' 23:59 ')).toBe(1439);
    expect(Number.isNaN(parseMinute('24:00'))).toBe(true);
    expect(Number.isNaN(parseMinute('09:60'))).toBe(true);
    expect(Number.isNaN(parseMinute('9'))).toBe(true);
    expect(Number.isNaN(parseMinute(''))).toBe(true);
  });

  it('summarises weekdays', () => {
    expect(weekdaySummary([1, 2, 3, 4, 5, 6, 7])).toBe('Every day');
    expect(weekdaySummary([5, 1, 2, 3, 4])).toBe('Weekdays');
    expect(weekdaySummary([7, 6])).toBe('Weekends');
    expect(weekdaySummary([1, 3, 5])).toBe('Mon, Wed, Fri');
  });

  it('labels overnight windows', () => {
    expect(profileWindowLabel(profile())).toBe('09:00-10:00');
    expect(profileWindowLabel(profile({ startMinute: 22 * 60, endMinute: 2 * 60 }))).toBe('22:00-02:00 overnight');
  });
});

describe('local-time resolver', () => {
  it('matches the selected weekday and half-open window', () => {
    const profiles = [profile()];
    expect(resolveVolumeProfile(profiles, at(5, 9, 0))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(5, 9, 30))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(5, 9, 59, 59))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(5, 10, 0))).toBeNull();
    expect(resolveVolumeProfile(profiles, at(5, 8, 59))).toBeNull();
    expect(resolveVolumeProfile(profiles, at(6, 9, 30))).toBeNull();
  });

  it('crosses midnight from the selected start day', () => {
    const profiles = [profile({ startMinute: 22 * 60, endMinute: 2 * 60 })];
    expect(resolveVolumeProfile(profiles, at(5, 23, 0))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(6, 1, 59))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(6, 2, 0))).toBeNull();
    expect(resolveVolumeProfile(profiles, at(5, 21, 59))).toBeNull();
    expect(resolveVolumeProfile(profiles, at(7, 1, 0))).toBeNull();
  });

  it('uses the start day rather than the following morning for overnight windows', () => {
    const profiles = [profile({ weekdays: [2], startMinute: 22 * 60, endMinute: 2 * 60 })];
    expect(resolveVolumeProfile(profiles, at(6, 23, 0))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(7, 1, 0))?.profile.id).toBe('p1');
    expect(resolveVolumeProfile(profiles, at(5, 23, 0))).toBeNull();
  });

  it('ignores disabled and invalid profiles', () => {
    expect(resolveVolumeProfile([profile({ enabled: false })], at(5, 9, 30))).toBeNull();
    expect(resolveVolumeProfile([profile({ endMinute: 9 * 60 })], at(5, 9, 30))).toBeNull();
  });

  it('returns null for empty or missing configurations', () => {
    expect(resolveVolumeProfile([], at(5, 9, 30))).toBeNull();
  });

  it('prefers higher priority, then the latest start, then the smallest id', () => {
    const low = profile({ id: 'low', startMinute: 9 * 60, endMinute: 12 * 60 });
    const high = profile({ id: 'high', startMinute: 10 * 60, endMinute: 11 * 60, priority: 5 });
    expect(resolveVolumeProfile([low, high], at(5, 10, 30))?.profile.id).toBe('high');
    expect(resolveVolumeProfile([low, high], at(5, 9, 30))?.profile.id).toBe('low');

    const early = profile({ id: 'early', startMinute: 9 * 60, endMinute: 12 * 60 });
    const late = profile({ id: 'late', startMinute: 10 * 60, endMinute: 11 * 60 });
    expect(resolveVolumeProfile([early, late], at(5, 10, 30))?.profile.id).toBe('late');

    const a = profile({ id: 'a', startMinute: 9 * 60, endMinute: 12 * 60 });
    const b = profile({ id: 'b', startMinute: 9 * 60, endMinute: 12 * 60 });
    expect(resolveVolumeProfile([b, a], at(5, 10, 30))?.profile.id).toBe('a');
  });

  it('reports the active window bounds in local time', () => {
    const active = resolveVolumeProfile([profile()], at(5, 9, 30));
    expect(active?.startAt).toBe(at(5, 9, 0).getTime());
    expect(active?.endAt).toBe(at(5, 10, 0).getTime());
  });
});

describe('persistence codec', () => {
  it('round-trips profiles', () => {
    const profiles = [profile(), profile({ id: 'p2', name: 'Evening', weekdays: [5], startMinute: 18 * 60, endMinute: 21 * 60 })];
    expect(decodeVolumeProfiles(encodeVolumeProfiles(profiles))).toEqual(profiles);
  });

  it('returns an empty list for missing or malformed data', () => {
    expect(decodeVolumeProfiles(null)).toEqual([]);
    expect(decodeVolumeProfiles('')).toEqual([]);
    expect(decodeVolumeProfiles('not json')).toEqual([]);
    expect(decodeVolumeProfiles('{}')).toEqual([]);
    expect(decodeVolumeProfiles('null')).toEqual([]);
    expect(sanitizeVolumeProfiles('nope')).toEqual([]);
  });

  it('drops invalid entries but keeps valid neighbours', () => {
    const raw = JSON.stringify([profile(), { id: '', name: 'Broken' }, profile({ id: 'p2', name: 'Evening' })]);
    expect(decodeVolumeProfiles(raw).map((entry) => entry.id)).toEqual(['p1', 'p2']);
  });

  it('drops duplicate ids and caps the list', () => {
    const duplicate = JSON.stringify([profile(), profile({ name: 'Second' })]);
    expect(decodeVolumeProfiles(duplicate)).toHaveLength(1);

    const many = Array.from({ length: MAX_VOLUME_PROFILES + 5 }, (_, i) => profile({ id: `p${i}` }));
    expect(decodeVolumeProfiles(JSON.stringify(many))).toHaveLength(MAX_VOLUME_PROFILES);
  });

  it('drops records with missing fields instead of inventing settings', () => {
    const raw = JSON.stringify([
      { id: 'p1', name: 'No enabled', targetVolumeFraction: 0.4, weekdays: [1], startMinute: 540, endMinute: 600, priority: 0 },
      { id: 'p2', name: 'No priority', targetVolumeFraction: 0.4, enabled: true, weekdays: [1], startMinute: 540, endMinute: 600 },
      { id: 'p3', name: 'No weekdays', targetVolumeFraction: 0.4, enabled: true, startMinute: 540, endMinute: 600, priority: 0 },
    ]);
    expect(decodeVolumeProfiles(raw)).toEqual([]);
  });

  it('normalises valid decoded fields', () => {
    const raw = JSON.stringify([{
      id: 'p1', name: '  Study  ', targetVolumeFraction: 0.555, enabled: true,
      weekdays: [3, 1, 3], startMinute: 540, endMinute: 600, priority: 0,
    }]);
    expect(decodeVolumeProfiles(raw)).toEqual([profile({
      name: 'Study', targetVolumeFraction: 0.56, weekdays: [1, 3],
    })]);
  });

  it('drops malformed collections and entries', () => {
    expect(decodeVolumeProfiles(JSON.stringify([1, 'x', null, []]))).toEqual([]);
    expect(decodeVolumeProfiles(JSON.stringify(profile()))).toEqual([]);
    expect(decodeVolumeProfiles(JSON.stringify([{ ...profile(), weekdays: [1, '2'] }]))).toEqual([]);
    expect(decodeVolumeProfiles(JSON.stringify([{ ...profile(), weekdays: [] }]))).toEqual([]);
  });

  it('encoder keeps the first duplicate id and drops later copies', () => {
    const decoded = decodeVolumeProfiles(encodeVolumeProfiles([
      profile({ name: 'First' }),
      profile({ name: 'Second' }),
    ]));
    expect(decoded).toHaveLength(1);
    expect(decoded[0].name).toBe('First');
  });

  it('encoder caps the profile count', () => {
    const many = Array.from({ length: MAX_VOLUME_PROFILES + 5 }, (_, i) => profile({ id: `p${i}` }));
    expect(decodeVolumeProfiles(encodeVolumeProfiles(many))).toHaveLength(MAX_VOLUME_PROFILES);
  });

  it('encoder normalises and drops invalid or incomplete entries', () => {
    const encoded = encodeVolumeProfiles([
      profile({ name: '  Study  ', targetVolumeFraction: 0.555, weekdays: [3, 1, 3] }),
      profile({ id: 'bad-target', targetVolumeFraction: 1.5 }),
      { id: 'missing-priority', name: 'Missing', targetVolumeFraction: 0.4, enabled: true,
        weekdays: [1], startMinute: 540, endMinute: 600 } as unknown as VolumeProfile,
    ]);
    expect(decodeVolumeProfiles(encoded)).toEqual([profile({
      name: 'Study', targetVolumeFraction: 0.56, weekdays: [1, 3],
    })]);
  });

  it('encoder and decoder agree on malformed input', () => {
    expect(encodeVolumeProfiles('nope' as unknown as VolumeProfile[])).toBe('[]');
    expect(decodeVolumeProfiles(encodeVolumeProfiles([null as unknown as VolumeProfile]))).toEqual([]);
  });

  it('generates unique ids', () => {
    const profiles: VolumeProfile[] = [];
    for (let i = 0; i < 50; i += 1) {
      const id = newVolumeProfileId(profiles, 1000);
      expect(profiles.some((entry) => entry.id === id)).toBe(false);
      profiles.push(profile({ id }));
    }
    expect(new Set(profiles.map((entry) => entry.id)).size).toBe(50);
  });
});

describe('profile actions', () => {
  it('adds, normalises and sorts profiles', () => {
    expect(upsertVolumeProfile(profile({ name: '  Morning  ' }))).toBeNull();
    expect(upsertVolumeProfile(profile({ id: 'p2', name: 'Evening', startMinute: 18 * 60, endMinute: 21 * 60 }))).toBeNull();
    expect(getState().volumeProfiles.map((entry) => entry.id)).toEqual(['p1', 'p2']);
    expect(getState().volumeProfiles[0].name).toBe('Morning');
  });

  it('replaces an existing id instead of duplicating it', () => {
    upsertVolumeProfile(profile());
    upsertVolumeProfile(profile({ name: 'Updated' }));
    expect(getState().volumeProfiles).toHaveLength(1);
    expect(getState().volumeProfiles[0].name).toBe('Updated');
  });

  it('refuses invalid input without changing state', () => {
    expect(upsertVolumeProfile(profile({ weekdays: [] }))).toBe('invalid_weekdays');
    expect(getState().volumeProfiles).toEqual([]);
  });

  it('caps the number of saved profiles', () => {
    for (let i = 0; i < MAX_VOLUME_PROFILES; i += 1) {
      expect(upsertVolumeProfile(profile({ id: `p${i}` }))).toBeNull();
    }
    expect(upsertVolumeProfile(profile({ id: 'overflow' }))).toBe('too_many_profiles');
    expect(getState().volumeProfiles).toHaveLength(MAX_VOLUME_PROFILES);
  });

  it('removes and toggles profiles', () => {
    upsertVolumeProfile(profile());
    setVolumeProfileEnabled('p1', false);
    expect(getState().volumeProfiles[0].enabled).toBe(false);
    removeVolumeProfile('p1');
    expect(getState().volumeProfiles).toEqual([]);
  });
});
