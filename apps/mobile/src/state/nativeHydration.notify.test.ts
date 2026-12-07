import { afterEach, describe, expect, it, vi } from 'vitest';
import type { NativeInboxEntry, NotificationRankedEvent } from '../../modules/attune-native';
import { getState, initialState, setState } from './store';
import { deriveFeatureStatuses, refreshNotifications, startNativeHydration } from './nativeHydration';

const native = vi.hoisted(() => ({
  getStatusSnapshot: vi.fn(async () => ({ cameraPermission: true })),
  getInterruptibility: vi.fn(async () => ({})),
  getNotificationRecords: vi.fn(),
  getInbox: vi.fn(),
  getPeople: vi.fn(async () => []),
  getAmbientHistory: vi.fn(async () => []),
  getHistory: vi.fn(async () => ({ records: [] })),
  addListener: vi.fn(),
}));
vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => native }));
vi.mock('react-native', () => ({ AppState: { addEventListener: () => ({ remove: vi.fn() }) } }));

function record(text: string, postedAtMs: number): NotificationRankedEvent {
  return {
    id: 'chat', packageName: 'com.whatsapp', postedAtMs, text, score: 50, baseScore: 50,
    senderTier: 'UNKNOWN', urgencyScore: 0, reasonCodes: [], adaptation: 'KEEP_ORIGINAL',
  };
}

describe('Priority Inbox hydration', () => {
  let stop: (() => void) | undefined;
  afterEach(() => {
    stop?.();
    stop = undefined;
    setState(initialState);
    vi.clearAllMocks();
  });

  it('shows the Android ranking switch state in preference to the saved UI state', () => {
    const saved = {
      notify: true, keyboard: false, focus: false, attention: false, volume: false,
    };
    const status = deriveFeatureStatuses({
      notificationListenerConnected: true,
      notificationHealth: { adaptationEnabled: false },
    }, initialState.permissions, saved);
    expect(status.notify).toMatchObject({ enabled: false, mode: 'off' });
    expect(deriveFeatureStatuses({}, initialState.permissions, saved).notify.enabled).toBe(true);
  });

  it('hydrates stored rankings through the actual inbox method', async () => {
    native.getInbox.mockResolvedValue([]);
    native.getNotificationRecords.mockResolvedValue([record('stored', 1_000)]);
    await refreshNotifications();
    expect(native.getInbox).toHaveBeenCalledOnce();
    expect(getState().notifications[0].text).toBe('stored');
  });

  it('keeps a newer live event when a whole-app snapshot completes later', async () => {
    let resolveInbox!: (entries: NativeInboxEntry[]) => void;
    native.getInbox.mockReturnValueOnce(new Promise((resolve) => { resolveInbox = resolve; }));
    native.getNotificationRecords.mockResolvedValue([record('older', 1_000)]);
    const listeners = new Map<string, (value: NotificationRankedEvent) => void>();
    native.addListener.mockImplementation((name: string, callback: (value: NotificationRankedEvent) => void) => {
      listeners.set(name, callback);
      return { remove: () => { listeners.delete(name); } };
    });

    stop = startNativeHydration();
    listeners.get('onNotificationRanked')?.(record('newer', 2_000));
    resolveInbox([]);
    await vi.waitFor(() => expect(getState().permissions.camera).toBe('granted'));
    expect(getState().notifications[0].text).toBe('newer');
  });
});
