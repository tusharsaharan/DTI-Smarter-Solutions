import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const harness = vi.hoisted(() => ({
  native: null as { syncVolumeProfiles?: ReturnType<typeof vi.fn> } | null,
  syncVolumeProfiles: vi.fn(),
}));

vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => harness.native }));

const flush = async () => {
  await new Promise((resolve) => setTimeout(resolve, 0));
  await new Promise((resolve) => setTimeout(resolve, 0));
};

const morning = {
  id: 'p1', name: 'Morning', targetVolumeFraction: 0.4, enabled: true,
  weekdays: [1], startMinute: 540, endMinute: 600, priority: 0,
};

describe('native profile sync', () => {
  beforeEach(() => {
    vi.resetModules();
    vi.resetAllMocks();
    harness.native = { syncVolumeProfiles: harness.syncVolumeProfiles };
    harness.syncVolumeProfiles.mockResolvedValue({ ok: true, count: 0 });
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  it('waits for hydration, sends canonical profiles, and dedupes unchanged state', async () => {
    const { setState } = await import('./store');
    const { startVolumeProfileSync } = await import('./volumeProfileSync');
    const stop = startVolumeProfileSync();

    setState({
      volumeProfiles: [{
        id: 'p1', name: '  Morning ', targetVolumeFraction: 0.555, enabled: true,
        weekdays: [3, 1, 3], startMinute: 540, endMinute: 600, priority: 0,
      }],
    });
    await flush();
    expect(harness.syncVolumeProfiles).not.toHaveBeenCalled();

    setState({ hydrated: true });
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(1);
    expect(JSON.parse(harness.syncVolumeProfiles.mock.calls[0][0] as string)).toEqual([{
      id: 'p1', name: 'Morning', targetVolumeFraction: 0.56, enabled: true,
      weekdays: [1, 3], startMinute: 540, endMinute: 600, priority: 0,
    }]);

    setState((state) => ({ volumeProfiles: [...state.volumeProfiles] }));
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(1);

    stop();
  });

  it('does nothing when native is unavailable', async () => {
    harness.native = null;
    const { setState } = await import('./store');
    const { startVolumeProfileSync } = await import('./volumeProfileSync');
    const stop = startVolumeProfileSync();

    setState({ hydrated: true, volumeProfiles: [morning] });
    await flush();
    expect(harness.syncVolumeProfiles).not.toHaveBeenCalled();

    stop();
  });

  it('does not crash when an older native build lacks the sync method', async () => {
    harness.native = {};
    const { setState } = await import('./store');
    const { startVolumeProfileSync } = await import('./volumeProfileSync');
    const stop = startVolumeProfileSync();

    expect(() => setState({ hydrated: true, volumeProfiles: [morning] })).not.toThrow();
    await flush();
    expect(harness.syncVolumeProfiles).not.toHaveBeenCalled();

    stop();
  });

  it('sends the latest payload when state changes during an in-flight sync', async () => {
    const gate = { release: () => {} };
    harness.syncVolumeProfiles.mockImplementationOnce(() => new Promise((resolve) => {
      gate.release = () => resolve({ ok: true, count: 0 });
    }));
    const { setState } = await import('./store');
    const { startVolumeProfileSync } = await import('./volumeProfileSync');
    setState({ hydrated: true });
    const stop = startVolumeProfileSync();
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(1);

    setState({ volumeProfiles: [morning] });
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(1);

    gate.release();
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(2);
    expect(JSON.parse(harness.syncVolumeProfiles.mock.calls[1][0] as string)).toEqual([morning]);

    stop();
  });

  it('retries on the next change after a failed sync', async () => {
    harness.syncVolumeProfiles.mockResolvedValueOnce({ ok: false, count: 0, error: 'write_failed' });
    const { setState } = await import('./store');
    const { startVolumeProfileSync } = await import('./volumeProfileSync');
    setState({ hydrated: true });
    const stop = startVolumeProfileSync();
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(1);

    setState({ volumeProfiles: [morning] });
    await flush();
    expect(harness.syncVolumeProfiles).toHaveBeenCalledTimes(2);
    expect(JSON.parse(harness.syncVolumeProfiles.mock.calls[1][0] as string)).toEqual([morning]);

    stop();
  });
});
