import { describe, expect, it, vi } from 'vitest';
import { initialState } from './store';
import { deriveFeatureStatuses } from './nativeHydration';

vi.mock('../../modules/attune-native', () => ({ getAttuneNative: () => null }));
vi.mock('react-native', () => ({ AppState: { addEventListener: () => ({ remove: vi.fn() }) } }));

const enabled = { notify: false, keyboard: false, focus: false, attention: false, volume: true };

describe('Ambient Volume honest status', () => {
  it('reports off, never reduced, when the microphone is denied', () => {
    const permissions = { ...initialState.permissions, microphone: 'denied' as const };
    const status = deriveFeatureStatuses({ ambient: { running: false } }, permissions, enabled).volume;
    expect(status.mode).toBe('off');
    expect(status.missing).toEqual(['microphone']);
    expect(status.headline).toContain('Microphone');
  });

  it('reports full only while the microphone is granted and sensing is running', () => {
    const permissions = { ...initialState.permissions, microphone: 'granted' as const };
    expect(deriveFeatureStatuses({ ambient: { running: true } }, permissions, enabled).volume.mode).toBe('full');
    expect(deriveFeatureStatuses({ ambient: { running: false } }, permissions, enabled).volume.mode).toBe('off');
  });

  it('reports Context Mode only when the native fallback is active', () => {
    const permissions = { ...initialState.permissions, microphone: 'denied' as const, postNotifications: 'granted' as const };
    const status = deriveFeatureStatuses({
      ambient: { running: false },
      ambientProfiles: { contextModeActive: true },
    }, permissions, enabled).volume;
    expect(status.mode).toBe('reduced');
    expect(status.missing).toEqual([]);
    expect(status.headline).toContain('live noise measurement off');
  });

  it('reports off when the user has not enabled the feature, even with the microphone granted', () => {
    const permissions = { ...initialState.permissions, microphone: 'granted' as const };
    const status = deriveFeatureStatuses(
      { ambient: { running: true } },
      permissions,
      { ...enabled, volume: false },
    ).volume;
    expect(status.mode).toBe('off');
  });
});
