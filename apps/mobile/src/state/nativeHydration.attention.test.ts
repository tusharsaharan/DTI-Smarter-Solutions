import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getState, initialState, setState } from './store';
import { deriveFeatureStatuses, startNativeHydration } from './nativeHydration';
import { attentionDisplayLabel } from './attentionContract';

const harness = vi.hoisted(() => ({
  events: new Map<string, (event: Record<string, unknown>) => void>(),
  appEvents: new Map<string, (state: string) => void>(),
  native: {
    getStatusSnapshot: vi.fn(), getInterruptibility: vi.fn(), getNotificationRecords: vi.fn(),
    getAmbientHistory: vi.fn(), getHistory: vi.fn(), startService: vi.fn(), stopService: vi.fn(),
    addListener: vi.fn(),
  },
  app: { currentState: 'active', addEventListener: vi.fn() },
}));
vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => harness.native }));
vi.mock('react-native', () => ({ AppState: harness.app }));

describe('attention native hydration lifecycle', () => {
  let stop: (() => void) | undefined;
  const event = { source: 'camera', label: 'ATTENDED', confidence: .72, timestampMs: 10_000, validUntilMs: 12_000,
    motion: { reliable: true, postureReliable: true, posture: 'upright', moving: false } };
  const healthy = { attentionSensors: { running: true }, camera: { running: true }, cameraPermission: true, usageStatsAccess: true, attention: event };
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(10_000);
    setState({ ...initialState, features: { ...initialState.features, attention: { ...initialState.features.attention, enabled: true } } });
    harness.native.getStatusSnapshot.mockResolvedValue(healthy);
    harness.native.getInterruptibility.mockResolvedValue({});
    harness.native.getNotificationRecords.mockResolvedValue([]);
    harness.native.getAmbientHistory.mockResolvedValue([]);
    harness.native.getHistory.mockResolvedValue({ records: [] });
    harness.native.startService.mockResolvedValue(true);
    harness.native.stopService.mockResolvedValue(true);
    harness.native.addListener.mockImplementation((name: string, callback: (event: Record<string, unknown>) => void) => {
      harness.events.set(name, callback);
      return { remove: () => harness.events.delete(name) };
    });
    harness.app.currentState = 'active';
    harness.app.addEventListener.mockImplementation((name: string, callback: (state: string) => void) => {
      harness.appEvents.set(name, callback);
      return { remove: () => harness.appEvents.delete(name) };
    });
  });
  afterEach(() => {
    stop?.(); stop = undefined;
    setState(initialState);
    harness.events.clear(); harness.appEvents.clear();
    vi.clearAllMocks(); vi.useRealTimers();
  });

  it('expires the last live gaze and posture when native events stop', async () => {
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    expect(getState().attentionLive?.label).toBe('Likely looking at screen');
    expect(harness.native.startService).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(2001);
    expect(getState().attentionLive?.label).toBe('Attention uncertain');
    expect(getState().attentionLive?.confidence).toBe(0);
    expect(getState().attentionLive?.phonePosition).toBe('Position unavailable');
    expect(getState().features.attention.mode).not.toBe('full');
  });

  it('new fallback events replace camera uncertainty without claiming gaze', async () => {
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    harness.events.get('onAttentionFrame')!({ ...event, source: 'sensor_fusion', label: 'ATTENDED', confidence: .45, cameraReason: 'eyes_closed_or_occluded' });
    expect(getState().attentionLive?.label).toBe('Interaction suggests attention');
    expect(getState().attentionLive?.source).toBe('sensors');
    expect(getState().features.attention.mode).toBe('reduced');
    expect(getState().attentionLive?.cameraHint).toContain('Blinking');
    await vi.advanceTimersByTimeAsync(2001);
    expect(getState().attentionLive?.confidence).toBe(0);
  });

  it('holds the displayed gaze through brief uncertainty without changing the underlying reading', async () => {
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    const frame = (label: string) => harness.events.get('onAttentionFrame')!({
      ...event, label, timestampMs: Date.now(), validUntilMs: Date.now() + 2_000,
      reason: label === 'UNKNOWN' ? 'eyes_closed_or_occluded' : 'on_screen',
      confidence: label === 'UNKNOWN' ? 0 : .72,
    });
    const display = () => attentionDisplayLabel(getState().attentionLive!);

    frame('UNKNOWN');
    expect(display()).toBe('Likely looking at screen');
    expect(getState().attentionLive).toMatchObject({ label: 'Attention uncertain', confidence: 0 });
    await vi.advanceTimersByTimeAsync(500);
    frame('ATTENDED');
    await vi.advanceTimersByTimeAsync(250);
    frame('UNKNOWN');
    await vi.advanceTimersByTimeAsync(1_500);
    frame('UNKNOWN');
    await vi.advanceTimersByTimeAsync(1_499);
    expect(display()).toBe('Likely looking at screen');
    await vi.advanceTimersByTimeAsync(2);
    expect(display()).toBe('Attention uncertain');
    frame('ATTENDED');
    expect(display()).toBe('Likely looking at screen');
    frame('PASSIVE');
    expect(display()).toBe('Likely looking away');
  });

  it('restores an enabled preference once on foreground entry, not on every status change', async () => {
    const stopped = { ...healthy, camera: { running: false }, attentionSensors: { running: false } };
    harness.native.getStatusSnapshot.mockResolvedValueOnce(stopped).mockResolvedValue(healthy);
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    expect(harness.native.startService).toHaveBeenCalledOnce();
    expect(harness.native.startService).toHaveBeenCalledWith('attention');
    harness.events.get('onNativeStatusChanged')!({});
    await vi.advanceTimersByTimeAsync(0);
    expect(harness.native.startService).toHaveBeenCalledTimes(1);
  });

  it('does not label uncertain camera evidence full, or ignore denied usage access', () => {
    const permissions = { ...initialState.permissions, camera: 'granted' as const, usageAccess: 'granted' as const };
    const enabled = { notify: false, keyboard: false, focus: false, attention: true, volume: false };
    expect(deriveFeatureStatuses({ ...healthy, attention: { ...event, label: 'UNKNOWN', confidence: .25 } }, permissions, enabled).attention.mode).toBe('reduced');
    expect(deriveFeatureStatuses(healthy, { ...permissions, usageAccess: 'denied' }, enabled).attention.mode).toBe('reduced');
  });

  it('cleans up timers and subscriptions without a delayed state mutation', async () => {
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    stop(); stop = undefined;
    const before = getState().attentionLive;
    await vi.advanceTimersByTimeAsync(3000);
    expect(getState().attentionLive).toBe(before);
    expect(harness.events.size).toBe(0);
    expect(harness.appEvents.size).toBe(0);
  });
  it('does not replace a newer uncertain or away event with an older looking snapshot', async () => {
    let resolveHistory!: (value: { records: never[] }) => void;
    harness.native.getHistory.mockReturnValueOnce(new Promise((resolve) => { resolveHistory = resolve; }));
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    harness.events.get('onAttentionFrame')!({ ...event, label: 'UNKNOWN', confidence: 0, reason: 'eyes_closed_or_occluded' });
    resolveHistory({ records: [] });
    await vi.advanceTimersByTimeAsync(0);
    expect(getState().attentionLive?.label).toBe('Attention uncertain');
    expect(getState().attentionLive?.reason).toBe('eyes closed or occluded');
    expect(getState().features.attention.mode).not.toBe('full');
  });
  it('never restores live sensing data while the user has switched the feature off', async () => {
    setState({ features: { ...getState().features, attention: { ...getState().features.attention, enabled: false } } });
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    harness.events.get('onAttentionFrame')!(event);
    expect(getState().attentionLive).toBeNull();
    expect(getState().features.attention.mode).toBe('off');
    expect(harness.native.startService).not.toHaveBeenCalled();
  });
  it('keeps fresh camera sensing full when only the older motion reading expires', async () => {
    harness.native.getStatusSnapshot.mockResolvedValue({ ...healthy, attention: { ...event,
      motionTimestampMs: 9000, motionValidUntilMs: 11_000 } });
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(1001);
    expect(getState().attentionLive?.label).toBe('Likely looking at screen');
    expect(getState().attentionLive?.phonePosition).toBe('Position unavailable');
    expect(getState().features.attention.mode).toBe('full');
    await vi.advanceTimersByTimeAsync(1000);
    expect(getState().attentionLive?.label).toBe('Attention uncertain');
    expect(getState().features.attention.mode).toBe('reduced');
  });
  it('stops a delayed restoration if the user disables sensing before it finishes', async () => {
    let resolveStart!: (value: boolean) => void;
    harness.native.startService.mockReturnValueOnce(new Promise((resolve) => { resolveStart = resolve; }));
    harness.native.getStatusSnapshot.mockResolvedValue({ ...healthy, camera: { running: false }, attentionSensors: { running: false } });
    stop = startNativeHydration();
    await vi.advanceTimersByTimeAsync(0);
    expect(harness.native.startService).toHaveBeenCalledOnce();
    setState({ features: { ...getState().features, attention: { ...getState().features.attention, enabled: false } }, attentionLive: null });
    resolveStart(true);
    await vi.advanceTimersByTimeAsync(0);
    expect(harness.native.stopService).toHaveBeenCalledWith('attention');
    expect(getState().attentionLive).toBeNull();
    expect(getState().features.attention.mode).toBe('off');
  });
});
