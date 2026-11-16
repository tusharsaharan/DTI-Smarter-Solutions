type AttentionServices = {
  enabled: boolean;
  foreground: boolean;
  sensorsRunning: boolean;
  cameraRunning: boolean;
  cameraGranted: boolean;
};

/** Restore only the user's enabled preference, and only from a foreground entry.
 * Android still owns permission checks and foreground-service startup. */
export async function restoreAttentionSensing(
  services: AttentionServices,
  start: () => Promise<boolean>,
): Promise<boolean> {
  if (!services.enabled || !services.foreground) return false;
  if (services.sensorsRunning && (!services.cameraGranted || services.cameraRunning)) return false;
  try { return await start(); } catch { return false; }
}
