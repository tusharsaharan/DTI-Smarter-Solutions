import type { NativeAmbientProfileStatus } from '../../modules/attune-native';

const RESULT_TEXT: Record<string, string> = {
  scheduled_profile: 'Applied the scheduled ringer level.',
  already_at_target: 'Already at the scheduled level.',
  already_applied: 'This window is already applied.',
  no_enabled_profiles: 'No profiles are enabled.',
  no_active_profile: 'No profile is active now.',
  ringer_mode_silent: 'Left alone: the ringer is silent.',
  ringer_mode_vibrate: 'Left alone: the ringer is on vibrate.',
  ringer_mode_unknown: 'Left alone: ringer mode is unavailable.',
  headphones_connected: 'Left alone: headphones are connected.',
  volume_write_rejected: 'Android rejected the volume change.',
};

/** Human text for a native scheduler result code. Unknown codes pass through for honesty. */
export function ambientProfileResultText(result: string | null | undefined): string | null {
  if (!result) return null;
  return RESULT_TEXT[result] ?? result;
}

/** The one-line headline for the scheduler card. */
export function ambientProfileHeadline(
  status: NativeAmbientProfileStatus | null,
  profiles: { id: string; name: string }[],
): string | null {
  if (!status) return null;
  if (status.activeProfileId) {
    const name = profiles.find((profile) => profile.id === status.activeProfileId)?.name ?? status.activeProfileId;
    return `Active now: ${name}`;
  }
  return ambientProfileResultText(status.lastResult) ?? 'Scheduler status';
}
