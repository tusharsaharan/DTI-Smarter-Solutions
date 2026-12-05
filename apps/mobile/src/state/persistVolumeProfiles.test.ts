import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  storage: { getItemAsync: vi.fn(), setItemAsync: vi.fn(), removeItemAsync: vi.fn() },
  native: {
    configureFocus: vi.fn(), clearFocusLearning: vi.fn(), clearKeyboardLearning: vi.fn(), clearAmbientConfig: vi.fn(),
    stopService: vi.fn(), setNotificationAdaptationEnabled: vi.fn(), clearHistory: vi.fn(), getFocusStatus: vi.fn(),
    getStatusSnapshot: vi.fn(),
  },
}));

vi.mock('expo-sqlite/kv-store', () => ({ default: mocks.storage }));
vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => mocks.native }));

beforeEach(() => {
  vi.resetModules();
  vi.resetAllMocks();
  mocks.storage.setItemAsync.mockResolvedValue(undefined);
});

describe('profile persistence hydration', () => {
  it('restores saved profiles and drops corrupt entries', async () => {
    mocks.storage.getItemAsync.mockResolvedValue(JSON.stringify({
      onboarded: true,
      enabled: {},
      volumeProfiles: [
        { id: 'p1', name: 'Morning', targetVolumeFraction: 0.4, enabled: true, weekdays: [1], startMinute: 540, endMinute: 600, priority: 0 },
        { id: '', name: 'Broken' },
      ],
    }));

    const { hydrate } = await import('./persist');
    const { getState } = await import('./store');
    await hydrate();

    expect(getState().hydrated).toBe(true);
    expect(getState().volumeProfiles.map((profile) => profile.id)).toEqual(['p1']);
  });

  it('keeps working when older settings have no profiles', async () => {
    mocks.storage.getItemAsync.mockResolvedValue(JSON.stringify({ onboarded: true, enabled: {} }));

    const { hydrate } = await import('./persist');
    const { getState } = await import('./store');
    await hydrate();

    expect(getState().hydrated).toBe(true);
    expect(getState().volumeProfiles).toEqual([]);
  });

  it('keeps working when stored profiles are malformed', async () => {
    mocks.storage.getItemAsync.mockResolvedValue(JSON.stringify({
      onboarded: true,
      enabled: {},
      volumeProfiles: [{ id: 'p1', name: 'Broken', targetVolumeFraction: 9, weekdays: [], startMinute: 540, endMinute: 600 }],
    }));

    const { hydrate } = await import('./persist');
    const { getState } = await import('./store');
    await hydrate();

    expect(getState().hydrated).toBe(true);
    expect(getState().volumeProfiles).toEqual([]);
  });

  it('persists profile changes after hydration', async () => {
    mocks.storage.getItemAsync.mockResolvedValue(null);

    const { hydrate } = await import('./persist');
    const { upsertVolumeProfile } = await import('./volumeProfileActions');
    await hydrate();
    mocks.storage.setItemAsync.mockClear();

    expect(upsertVolumeProfile({
      id: 'p1', name: 'Morning', targetVolumeFraction: 0.4, enabled: true,
      weekdays: [1], startMinute: 540, endMinute: 600, priority: 0,
    })).toBeNull();

    expect(mocks.storage.setItemAsync).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(mocks.storage.setItemAsync.mock.calls[0][1] as string);
    expect(saved.volumeProfiles).toHaveLength(1);
    expect(saved.volumeProfiles[0].id).toBe('p1');
  });

  it('persists only canonical profiles from the settings boundary', async () => {
    mocks.storage.getItemAsync.mockResolvedValue(null);

    const { hydrate } = await import('./persist');
    const { setState } = await import('./store');
    await hydrate();
    mocks.storage.setItemAsync.mockClear();

    setState({ volumeProfiles: [
      { id: 'p1', name: '  Morning  ', targetVolumeFraction: 0.555, enabled: true,
        weekdays: [3, 1, 3], startMinute: 540, endMinute: 600, priority: 0 },
      { id: 'p1', name: 'Duplicate', targetVolumeFraction: 0.5, enabled: true,
        weekdays: [2], startMinute: 600, endMinute: 660, priority: 0 },
    ] });

    expect(mocks.storage.setItemAsync).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(mocks.storage.setItemAsync.mock.calls[0][1] as string);
    expect(saved.volumeProfiles).toEqual([{
      id: 'p1', name: 'Morning', targetVolumeFraction: 0.56, enabled: true,
      weekdays: [1, 3], startMinute: 540, endMinute: 600, priority: 0,
    }]);
  });
});
