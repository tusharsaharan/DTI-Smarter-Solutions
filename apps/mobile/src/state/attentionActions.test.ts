import { describe, expect, it, vi } from 'vitest';
import { restoreAttentionSensing } from './attentionActions';

describe('attention service restoration', () => {
  const stopped = { enabled: true, foreground: true, sensorsRunning: false, cameraRunning: false, cameraGranted: false };
  it('restores enabled sensing after cold launch without requiring camera or usage access', async () => {
    const start = vi.fn().mockResolvedValue(true);
    expect(await restoreAttentionSensing(stopped, start)).toBe(true);
    expect(start).toHaveBeenCalledOnce();
  });
  it('never silently starts disabled sensing or starts from background', async () => {
    const start = vi.fn();
    expect(await restoreAttentionSensing({ ...stopped, enabled: false }, start)).toBe(false);
    expect(await restoreAttentionSensing({ ...stopped, foreground: false }, start)).toBe(false);
    expect(start).not.toHaveBeenCalled();
  });
  it('does not restart healthy services but can restore a newly permitted camera', async () => {
    const start = vi.fn().mockResolvedValue(true);
    expect(await restoreAttentionSensing({ ...stopped, sensorsRunning: true }, start)).toBe(false);
    expect(await restoreAttentionSensing({ ...stopped, sensorsRunning: true, cameraRunning: true, cameraGranted: true }, start)).toBe(false);
    expect(start).not.toHaveBeenCalled();
    expect(await restoreAttentionSensing({ ...stopped, sensorsRunning: true, cameraGranted: true }, start)).toBe(true);
    expect(start).toHaveBeenCalledOnce();
  });
  it('reports Android rejection honestly', async () => {
    expect(await restoreAttentionSensing(stopped, async () => false)).toBe(false);
    expect(await restoreAttentionSensing(stopped, async () => { throw new Error('foreground start rejected'); })).toBe(false);
  });
});
