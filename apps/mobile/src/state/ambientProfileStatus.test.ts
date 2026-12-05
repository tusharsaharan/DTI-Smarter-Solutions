import { describe, expect, it } from 'vitest';
import type { NativeAmbientProfileStatus } from '../../modules/attune-native';
import { ambientProfileHeadline, ambientProfileResultText } from './ambientProfileStatus';

const base: NativeAmbientProfileStatus = {
  armed: true,
  enabledProfileCount: 1,
  activeProfileId: null,
  nextBoundaryAtMs: null,
  lastResult: 'no_active_profile',
  lastTargetVolume: null,
  lastAppliedAtMs: null,
  ownsRingVolume: false,
  originalRingVolume: null,
  timeZone: 'Asia/Kolkata',
  source: 'scheduled_profile',
  confidence: null,
  limitations: [],
};

describe('ambient profile status text', () => {
  it('maps known result codes to honest copy', () => {
    expect(ambientProfileResultText('scheduled_profile')).toBe('Applied the scheduled ringer level.');
    expect(ambientProfileResultText('headphones_connected')).toBe('Left alone: headphones are connected.');
    expect(ambientProfileResultText('ringer_mode_silent')).toBe('Left alone: the ringer is silent.');
  });

  it('passes unknown codes through and handles empty values', () => {
    expect(ambientProfileResultText('future_code')).toBe('future_code');
    expect(ambientProfileResultText(null)).toBeNull();
    expect(ambientProfileResultText('')).toBeNull();
  });

  it('prefers the active profile name and falls back to its id', () => {
    expect(ambientProfileHeadline({ ...base, activeProfileId: 'p1', lastResult: 'already_applied' },
      [{ id: 'p1', name: 'Morning' }])).toBe('Active now: Morning');
    expect(ambientProfileHeadline({ ...base, activeProfileId: 'gone' }, [])).toBe('Active now: gone');
  });

  it('falls back to the result or a neutral label', () => {
    expect(ambientProfileHeadline(base, [])).toBe('No profile is active now.');
    expect(ambientProfileHeadline({ ...base, lastResult: null }, [])).toBe('Scheduler status');
    expect(ambientProfileHeadline(null, [])).toBeNull();
  });
});
