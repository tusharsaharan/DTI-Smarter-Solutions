import type { VolumeProfile } from './types';

/**
 * Pure model for saved Ambient Volume profiles: validation, a local-time resolver and
 * defensive serialisation. Nothing here changes the ringer; scheduling is a later milestone.
 */

export const MAX_VOLUME_PROFILES = 32;
export const MAX_PROFILE_NAME = 60;
export const MAX_PROFILE_ID = 64;
export const MAX_PROFILE_PRIORITY = 10;
export const MINUTES_PER_DAY = 1440;

export const WEEKDAY_LABELS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'] as const;

export type VolumeProfileError =
  | 'invalid_profile'
  | 'invalid_id'
  | 'invalid_name'
  | 'invalid_target_volume'
  | 'invalid_weekdays'
  | 'invalid_time'
  | 'invalid_priority'
  | 'duplicate_profile_id'
  | 'too_many_profiles';

const ERROR_TEXT: Record<VolumeProfileError, string> = {
  invalid_profile: 'This profile could not be read. Check every field and try again.',
  invalid_id: 'This profile has an invalid ID. Remove it and add it again.',
  invalid_name: 'Enter a name up to 60 characters.',
  invalid_target_volume: 'Choose a target volume between 0% and 100%.',
  invalid_weekdays: 'Choose at least one weekday, without duplicates.',
  invalid_time: 'Enter a start and end time in 24-hour HH:MM. Start and end cannot be the same.',
  invalid_priority: 'Choose a priority between 0 and 10.',
  duplicate_profile_id: 'Two profiles share the same ID. Remove one and try again.',
  too_many_profiles: 'You can save up to 32 profiles.',
};

export function volumeProfileError(error: VolumeProfileError | string | null | undefined): string | null {
  if (!error) return null;
  return ERROR_TEXT[error as VolumeProfileError] ?? 'This profile could not be saved. Check every field and try again.';
}

export function isMinuteOfDay(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value < MINUTES_PER_DAY;
}

export function formatMinute(minute: number): string {
  const m = ((Math.round(minute) % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY;
  return `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`;
}

/** Parses 24-hour HH:MM. Returns NaN for anything else, including 24:00. */
export function parseMinute(text: string): number {
  const match = /^(\d{1,2}):(\d{2})$/.exec(text.trim());
  if (!match) return NaN;
  const hour = Number(match[1]);
  const minute = Number(match[2]);
  if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return NaN;
  return hour * 60 + minute;
}

export function validateVolumeProfile(profile: VolumeProfile): VolumeProfileError | null {
  if (!profile || typeof profile !== 'object') return 'invalid_profile';
  if (typeof profile.id !== 'string' || !/^[A-Za-z0-9._:-]{1,64}$/.test(profile.id)) return 'invalid_id';
  const name = typeof profile.name === 'string' ? profile.name.trim() : '';
  if (!name || name.length > MAX_PROFILE_NAME) return 'invalid_name';
  if (typeof profile.targetVolumeFraction !== 'number' || !Number.isFinite(profile.targetVolumeFraction)
    || profile.targetVolumeFraction < 0 || profile.targetVolumeFraction > 1) return 'invalid_target_volume';
  if (!Array.isArray(profile.weekdays) || profile.weekdays.length === 0 || profile.weekdays.length > 7)
    return 'invalid_weekdays';
  const days = new Set<number>();
  for (const day of profile.weekdays) {
    if (!Number.isInteger(day) || day < 1 || day > 7 || days.has(day)) return 'invalid_weekdays';
    days.add(day);
  }
  if (!isMinuteOfDay(profile.startMinute) || !isMinuteOfDay(profile.endMinute)
    || profile.startMinute === profile.endMinute) return 'invalid_time';
  if (typeof profile.priority !== 'number' || !Number.isInteger(profile.priority)
    || profile.priority < 0 || profile.priority > MAX_PROFILE_PRIORITY) return 'invalid_priority';
  return null;
}

export function validateVolumeProfiles(profiles: VolumeProfile[]): VolumeProfileError | null {
  if (!Array.isArray(profiles)) return 'invalid_profile';
  if (profiles.length > MAX_VOLUME_PROFILES) return 'too_many_profiles';
  const ids = new Set<string>();
  for (const profile of profiles) {
    const error = validateVolumeProfile(profile);
    if (error) return error;
    if (ids.has(profile.id)) return 'duplicate_profile_id';
    ids.add(profile.id);
  }
  return null;
}

/** Trims the name, de-duplicates weekdays and rounds the target to whole percent. */
export function normalizeVolumeProfile(profile: VolumeProfile): VolumeProfile {
  return {
    ...profile,
    name: profile.name.trim(),
    weekdays: [...new Set(profile.weekdays)].sort((a, b) => a - b),
    targetVolumeFraction: Math.round(profile.targetVolumeFraction * 100) / 100,
    priority: Math.trunc(profile.priority),
  };
}

export function sortVolumeProfiles(profiles: VolumeProfile[]): VolumeProfile[] {
  return [...profiles].sort((a, b) => a.startMinute - b.startMinute
    || a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
}

export function newVolumeProfileId(profiles: VolumeProfile[], now = Date.now()): string {
  const used = new Set(profiles.map((profile) => profile.id));
  const base = `profile-${now.toString(36)}`;
  let id = base;
  let suffix = 1;
  while (used.has(id)) id = `${base}-${suffix++}`;
  return id;
}

export function weekdaySummary(weekdays: number[]): string {
  const days = [...new Set(weekdays)].filter((day) => Number.isInteger(day) && day >= 1 && day <= 7)
    .sort((a, b) => a - b);
  if (days.length === 7) return 'Every day';
  if (days.length === 5 && days.every((day, index) => day === index + 1)) return 'Weekdays';
  if (days.length === 2 && days[0] === 6 && days[1] === 7) return 'Weekends';
  return days.map((day) => WEEKDAY_LABELS[day - 1]).join(', ');
}

export function profileWindowLabel(profile: VolumeProfile): string {
  const overnight = profile.endMinute < profile.startMinute;
  return `${formatMinute(profile.startMinute)}-${formatMinute(profile.endMinute)}${overnight ? ' overnight' : ''}`;
}

export interface ActiveVolumeProfile {
  profile: VolumeProfile;
  /** Epoch milliseconds when this window started. */
  startAt: number;
  /** Epoch milliseconds when this window ends (exclusive). */
  endAt: number;
}

const MINUTE_MS = 60_000;
const HOUR_MS = 3_600_000;

function isoWeekday(date: Date): number {
  const day = date.getDay();
  return day === 0 ? 7 : day;
}

/** Local date at noon: date arithmetic and weekday reads stay stable across midnight transitions. */
function localDateAt(date: Date, offsetDays: number): Date {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate() + offsetDays, 12, 0, 0, 0);
}

function matchesLocalParts(date: Date, year: number, month: number, day: number, hour: number, minute: number): boolean {
  return date.getFullYear() === year && date.getMonth() === month && date.getDate() === day
    && date.getHours() === hour && date.getMinutes() === minute;
}

function nearbyOffsets(year: number, month: number, day: number, hour: number, minute: number): number[] {
  // A gap or overlap is at most a few hours wide, so +/- 12h samples both sides.
  const guess = new Date(year, month, day, hour, minute, 0, 0).getTime();
  const offsets = new Set<number>();
  for (const sample of [guess - 12 * HOUR_MS, guess, guess + 12 * HOUR_MS]) {
    offsets.add(new Date(sample).getTimezoneOffset());
  }
  return [...offsets];
}

function firstInstantWithNewOffset(earlier: number, later: number): number {
  const oldOffset = new Date(earlier).getTimezoneOffset();
  let lo = earlier;
  let hi = later;
  while (hi - lo > 1) {
    const mid = Math.floor((lo + hi) / 2);
    if (new Date(mid).getTimezoneOffset() === oldOffset) lo = mid;
    else hi = mid;
  }
  return hi;
}

/**
 * Resolves a local wall-clock minute to epoch milliseconds.
 * - Existing time: that instant.
 * - Ambiguous fall-back time: the earlier (first) occurrence.
 * - Nonexistent spring-forward time: the transition instant, i.e. the first instant after the gap.
 */
function localMinuteInstant(year: number, month: number, day: number, minute: number): number {
  const hour = Math.floor(minute / 60);
  const min = minute % 60;
  const offsets = nearbyOffsets(year, month, day, hour, min);
  const matches: number[] = [];
  for (const offset of offsets) {
    const instant = Date.UTC(year, month, day, hour, min) + offset * MINUTE_MS;
    if (matchesLocalParts(new Date(instant), year, month, day, hour, min)) matches.push(instant);
  }
  if (matches.length > 0) return Math.min(...matches);
  // A spring-forward boundary does not exist. Clamp it to the transition instant so the
  // window cannot start after (or end before) the supplied instant.
  const candidates = offsets.map((offset) => Date.UTC(year, month, day, hour, min) + offset * MINUTE_MS);
  const earlier = Math.min(...candidates);
  const later = Math.max(...candidates);
  return earlier === later ? earlier : firstInstantWithNewOffset(earlier, later);
}

function windowFor(profile: VolumeProfile, at: Date): { startAt: number; endAt: number } | null {
  const atMs = at.getTime();
  const overnight = profile.endMinute < profile.startMinute;
  let best: { startAt: number; endAt: number } | null = null;
  // Windows last under ~25h, so only recent local start days can contain `at`.
  for (let offset = -2; offset <= 0; offset += 1) {
    const startDay = localDateAt(at, offset);
    if (!profile.weekdays.includes(isoWeekday(startDay))) continue;
    const endDay = overnight ? localDateAt(at, offset + 1) : startDay;
    const startAt = localMinuteInstant(startDay.getFullYear(), startDay.getMonth(), startDay.getDate(), profile.startMinute);
    const endAt = localMinuteInstant(endDay.getFullYear(), endDay.getMonth(), endDay.getDate(), profile.endMinute);
    // A window wholly inside a spring-forward gap collapses to empty.
    if (startAt >= endAt) continue;
    if (startAt <= atMs && atMs < endAt && (!best || startAt > best.startAt)) best = { startAt, endAt };
  }
  return best;
}

function outranks(candidate: ActiveVolumeProfile, current: ActiveVolumeProfile): boolean {
  if (candidate.profile.priority !== current.profile.priority)
    return candidate.profile.priority > current.profile.priority;
  if (candidate.startAt !== current.startAt) return candidate.startAt > current.startAt;
  return candidate.profile.id < current.profile.id;
}

/** Highest-priority enabled profile whose resolved epoch window contains `at`. Pure and side-effect free. */
export function resolveVolumeProfile(profiles: VolumeProfile[], at: Date = new Date()): ActiveVolumeProfile | null {
  if (!Array.isArray(profiles) || profiles.length === 0) return null;
  let best: ActiveVolumeProfile | null = null;
  for (const profile of profiles) {
    if (!profile.enabled || validateVolumeProfile(profile)) continue;
    const window = windowFor(profile, at);
    if (!window) continue;
    const candidate = { profile, ...window };
    if (!best || outranks(candidate, best)) best = candidate;
  }
  return best;
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown> : null;
}

/**
 * Requires every model field, then canonicalises it. Missing fields are never invented:
 * an incomplete or wrongly typed record is dropped instead of being completed with defaults.
 */
export function sanitizeVolumeProfile(value: unknown): VolumeProfile | null {
  const raw = asRecord(value);
  if (!raw) return null;
  if (typeof raw.id !== 'string' || typeof raw.name !== 'string'
    || typeof raw.targetVolumeFraction !== 'number' || typeof raw.enabled !== 'boolean'
    || !Array.isArray(raw.weekdays) || !raw.weekdays.every((day): day is number => typeof day === 'number')
    || typeof raw.startMinute !== 'number' || typeof raw.endMinute !== 'number'
    || typeof raw.priority !== 'number') return null;
  const normalized = normalizeVolumeProfile({
    id: raw.id,
    name: raw.name,
    targetVolumeFraction: raw.targetVolumeFraction,
    enabled: raw.enabled,
    weekdays: raw.weekdays,
    startMinute: raw.startMinute,
    endMinute: raw.endMinute,
    priority: raw.priority,
  });
  return validateVolumeProfile(normalized) ? null : normalized;
}

/** Sanitises an already-parsed array, dropping malformed entries, duplicates and overflow. */
export function sanitizeVolumeProfiles(value: unknown): VolumeProfile[] {
  if (!Array.isArray(value)) return [];
  const seen = new Set<string>();
  const profiles: VolumeProfile[] = [];
  for (const item of value) {
    if (profiles.length >= MAX_VOLUME_PROFILES) break;
    const profile = sanitizeVolumeProfile(item);
    if (!profile || seen.has(profile.id)) continue;
    seen.add(profile.id);
    profiles.push(profile);
  }
  return profiles;
}

/** Decodes a persisted JSON array, dropping malformed entries, duplicates and overflow. */
export function decodeVolumeProfiles(raw: string | null | undefined): VolumeProfile[] {
  if (!raw) return [];
  try {
    return sanitizeVolumeProfiles(JSON.parse(raw));
  } catch {
    return [];
  }
}

/** Encodes the canonical form: drops invalid entries, duplicate IDs and overflow, and normalises values. */
export function encodeVolumeProfiles(profiles: VolumeProfile[]): string {
  return JSON.stringify(sanitizeVolumeProfiles(profiles));
}
