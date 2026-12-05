import { getState, setState } from './store';
import type { VolumeProfile } from './types';
import {
  MAX_VOLUME_PROFILES,
  normalizeVolumeProfile,
  sortVolumeProfiles,
  validateVolumeProfile,
  validateVolumeProfiles,
} from './volumeProfiles';

/** Adds or replaces a profile. Returns a machine-readable error code, or null on success. */
export function upsertVolumeProfile(profile: VolumeProfile): string | null {
  const normalized = normalizeVolumeProfile(profile);
  const error = validateVolumeProfile(normalized);
  if (error) return error;
  const others = getState().volumeProfiles.filter((existing) => existing.id !== normalized.id);
  if (others.length >= MAX_VOLUME_PROFILES) return 'too_many_profiles';
  const next = sortVolumeProfiles([...others, normalized]);
  const listError = validateVolumeProfiles(next);
  if (listError) return listError;
  setState({ volumeProfiles: next });
  return null;
}

export function removeVolumeProfile(id: string): void {
  setState((state) => ({ volumeProfiles: state.volumeProfiles.filter((profile) => profile.id !== id) }));
}

export function setVolumeProfileEnabled(id: string, enabled: boolean): void {
  setState((state) => ({
    volumeProfiles: state.volumeProfiles.map((profile) => profile.id === id ? { ...profile, enabled } : profile),
  }));
}
