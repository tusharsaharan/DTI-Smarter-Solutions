import { afterEach, describe, expect, it, vi } from 'vitest';
import { getState, initialState, setState } from './store';
import { startNativeHydration } from './nativeHydration';

const native = vi.hoisted(() => ({
  getStatusSnapshot: vi.fn(), getInterruptibility: vi.fn(), getNotificationRecords: vi.fn(),
  getInbox: vi.fn(), getPeople: vi.fn(), getAmbientHistory: vi.fn(), getHistory: vi.fn(),
  addListener: vi.fn(() => ({ remove: vi.fn() })),
}));
vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => native }));
vi.mock('react-native', () => ({ AppState: { addEventListener: () => ({ remove: vi.fn() }) } }));

const evidence = {
  capturedAtMs: 1_700_000_000_000,
  freshnessWindowMs: 120_000,
  signals: {
    calendarBusy: {
      status: 'available',
      value: true,
      source: 'calendar_instances',
      observedAtMs: 1_700_000_000_000,
      fresh: true,
      reason: null,
    },
    headphones: {
      status: 'unavailable',
      value: 'unknown',
      source: 'audio_manager',
      observedAtMs: null,
      fresh: false,
      reason: 'audio_service_unavailable',
    },
  },
  captureWarnings: [],
};

describe('context evidence hydration', () => {
  afterEach(() => { setState(initialState); vi.clearAllMocks(); });

  it('maps native evidence into app context state', async () => {
    native.getStatusSnapshot.mockResolvedValue({});
    native.getInterruptibility.mockResolvedValue({ score: 62, capturedAtMs: 1, evidence });
    native.getNotificationRecords.mockResolvedValue([]);
    native.getInbox.mockResolvedValue([]);
    native.getPeople.mockResolvedValue([]);
    native.getAmbientHistory.mockResolvedValue([]);
    native.getHistory.mockResolvedValue({ records: [] });
    const stop = startNativeHydration();
    await vi.waitFor(() => expect(getState().context?.evidence).toBeTruthy());
    stop();
    expect(getState().context?.evidence?.signals.calendarBusy.value).toBe(true);
    expect(getState().context?.evidence?.signals.headphones.value).toBe('unknown');
  });

  it('stays null when an older native response omits evidence', async () => {
    native.getStatusSnapshot.mockResolvedValue({});
    native.getInterruptibility.mockResolvedValue({ score: 62, capturedAtMs: 1 });
    native.getNotificationRecords.mockResolvedValue([]);
    native.getInbox.mockResolvedValue([]);
    native.getPeople.mockResolvedValue([]);
    native.getAmbientHistory.mockResolvedValue([]);
    native.getHistory.mockResolvedValue({ records: [] });
    const stop = startNativeHydration();
    await vi.waitFor(() => expect(getState().context?.at).toBeGreaterThan(0));
    stop();
    expect(getState().context?.evidence).toBeNull();
  });
});
