import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getState, initialState, setState } from './store';
import { syncNativeFeature, toggleFeature } from './nativeActions';

const harness = vi.hoisted(() => ({
  native: { startService: vi.fn(), stopService: vi.fn() },
  requestMicrophone: vi.fn(),
}));
vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => harness.native }));
vi.mock('./permissionInfo', () => ({ requestMicrophone: harness.requestMicrophone }));

describe('Ambient Volume microphone permission flow', () => {
  beforeEach(() => {
    setState(initialState);
    harness.native.startService.mockResolvedValue(true);
    harness.native.stopService.mockResolvedValue(true);
    harness.requestMicrophone.mockReset();
  });
  afterEach(() => {
    setState(initialState);
    vi.clearAllMocks();
  });

  it('requests the microphone only when the user enables the feature, then starts sensing', async () => {
    harness.requestMicrophone.mockResolvedValue('granted');
    const started = await syncNativeFeature('volume', true);
    expect(harness.requestMicrophone).toHaveBeenCalledOnce();
    expect(harness.native.startService).toHaveBeenCalledWith('ambient');
    expect(started).toBe(true);
    expect(getState().permissions.microphone).toBe('granted');
  });

  it('stays off and never starts sensing when the microphone is denied', async () => {
    harness.requestMicrophone.mockResolvedValue('denied');
    const enabled = await toggleFeature('volume', true);
    expect(enabled).toBe(false);
    expect(harness.native.startService).not.toHaveBeenCalled();
    expect(getState().permissions.microphone).toBe('denied');
    expect(getState().features.volume.enabled).toBe(false);
  });

  it('treats a permanent denial as denied and does not start sensing', async () => {
    harness.requestMicrophone.mockResolvedValue('settings');
    const enabled = await toggleFeature('volume', true);
    expect(enabled).toBe(false);
    expect(harness.native.startService).not.toHaveBeenCalled();
    expect(getState().permissions.microphone).toBe('denied');
  });

  it('stops sensing without asking for the microphone again', async () => {
    harness.requestMicrophone.mockResolvedValue('granted');
    setState({ features: { ...getState().features, volume: { ...getState().features.volume, enabled: true } } });
    const stopped = await syncNativeFeature('volume', false);
    expect(stopped).toBe(true);
    expect(harness.requestMicrophone).not.toHaveBeenCalled();
    expect(harness.native.stopService).toHaveBeenCalledWith('ambient');
  });

  it('does not touch the microphone permission for other features', async () => {
    await syncNativeFeature('attention', true);
    expect(harness.requestMicrophone).not.toHaveBeenCalled();
    expect(harness.native.startService).toHaveBeenCalledWith('attention');
  });
});
