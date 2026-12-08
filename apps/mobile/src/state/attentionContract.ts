import type { AppAttention, AttentionDay, AttentionLiveStatus, AttentionSource, AttentionSummary } from './types';

const finite = (value: unknown) => typeof value === 'number' && Number.isFinite(value) ? Math.max(0, value) : 0;
const map = (value: unknown): Record<string, unknown> => value && typeof value === 'object' && !Array.isArray(value)
  ? value as Record<string, unknown>
  : {};

export function attentionSource(value: unknown): AttentionSource {
  if (value === 'camera' || value === 'hybrid' || value === 'mixed') return value;
  if (value === 'sensor_fusion' || value === 'interaction' || value === 'sensors') return 'sensors';
  return 'usage';
}

const asMap = (value: unknown): Record<string, unknown> =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};

const gazeHints: Record<string, string> = {
  no_face_detected: 'The front camera cannot see your face. Check lighting and keep both eyes in view.',
  multiple_faces: 'More than one face is visible, so gaze stays unknown.',
  eyes_not_reliable: 'Both eyes need to be clearly visible to the front camera.',
  eyes_closed_or_occluded: 'Blinking or an obscured eye interrupted the gaze reading.',
  eye_direction_conflict: 'Eye signals disagree. Try Personal gaze check in your usual reading position.',
  eyes_disagree: 'Eye signals disagree. Try Personal gaze check in your usual reading position.',
  eye_directions_disagree: 'Eye signals disagree. Try Personal gaze check in your usual reading position.',
  head_pose_uncertain: 'This head position needs Personal gaze check, or a clearer view of both eyes.',
  gaze_near_boundary: 'Try Personal gaze check to distinguish the screen edge from looking away.',
  downward_gaze_needs_personal_check: 'Looking down can mean the lower screen. Personal gaze check helps distinguish it.',
  outside_calibrated_position: 'The phone or head position differs from your saved check. Return to that position or check again.',
  gaze_calibration_position_or_age_changed: 'Your saved check does not match this camera position. Run Personal gaze check again.',
  calibrated_eye_direction_uncertain: 'Gaze is near your checked boundary. Keep your usual reading position or check again.',
};

const LOOKING = 'Likely looking at screen';
const UNCERTAIN = 'Attention uncertain';
const CAMERA_UNCERTAIN_GRACE_MS = 3_000;

export function withAttentionDisplayGrace(
  live: AttentionLiveStatus,
  previous: AttentionLiveStatus | null,
  nowMs = Date.now(),
): AttentionLiveStatus {
  if (!live.cameraUncertain || live.label === 'Screen off or locked' || live.label === 'Pocket or covered' ||
    live.reason === 'face down estimate not gaze' || !previous) return live;
  const deadline = previous.source === 'camera' && previous.label === LOOKING && previous.confidence > 0 &&
    (previous.validUntilMs ?? 0) >= nowMs
    ? nowMs + CAMERA_UNCERTAIN_GRACE_MS : previous.lookingGraceUntilMs;
  return deadline !== undefined && deadline > nowMs ? { ...live, lookingGraceUntilMs: deadline } : live;
}

export function attentionDisplayLabel(live: AttentionLiveStatus): string {
  if (live.lookingGraceUntilMs !== undefined) return LOOKING;
  if (live.label === 'Screen off or locked' || live.source === 'camera') return live.label;
  return live.cameraUncertain ? UNCERTAIN : 'Camera unavailable';
}

export function motionDisplayLabel(live: AttentionLiveStatus | null): string {
  if (!live) return 'Waiting for motion';
  if (live.label === 'Screen off or locked') return live.label;
  if (live.motionEstimate && live.motionEstimate.label !== UNCERTAIN) return live.motionEstimate.label;
  const tilt = live.phoneTiltDegrees;
  if (tilt !== undefined && tilt >= 45 && tilt <= 135 &&
    (live.phonePosition === 'Phone upright' || live.phonePosition === 'Phone tilted')) {
    return `Reading angle · ${tilt}°`;
  }
  return live.phonePosition && live.phonePosition !== 'Position unavailable'
    ? live.phonePosition : live.motionEstimate?.label ?? 'Waiting for motion';
}

export function expireAttentionLive(live: AttentionLiveStatus, nowMs = Date.now()): AttentionLiveStatus {
  const attentionExpired = live.validUntilMs !== undefined && nowMs >= live.validUntilMs;
  const motionExpired = live.motionValidUntilMs !== undefined ? nowMs >= live.motionValidUntilMs : attentionExpired;
  const graceExpired = live.lookingGraceUntilMs !== undefined && nowMs >= live.lookingGraceUntilMs;
  const estimateExpired = live.motionEstimate !== undefined && nowMs >= live.motionEstimate.validUntilMs;
  if (!attentionExpired && !motionExpired && !graceExpired && !estimateExpired) return live;
  return {
    ...live,
    ...(attentionExpired ? { label: UNCERTAIN, confidence: 0, reason: 'Waiting for a fresh reading',
      cameraHint: undefined, validUntilMs: undefined } : {}),
    ...(graceExpired ? { lookingGraceUntilMs: undefined } : {}),
    ...(estimateExpired ? { motionEstimate: undefined } : {}),
    ...(motionExpired ? { phonePosition: 'Position unavailable', phoneTiltDegrees: undefined, phoneMovement: 'No fresh motion reading',
      motionValidUntilMs: undefined } : {}),
  };
}

export function mapAttentionLive(record: Record<string, unknown>, nowMs = Date.now()): AttentionLiveStatus {
  const source = attentionSource(record.source);
  const label = typeof record.label === 'string' ? record.label : 'UNKNOWN';
  const labels: Record<string, string> = {
    ATTENDED: source === 'camera' ? LOOKING : 'Interaction suggests attention',
    PASSIVE: source === 'camera' ? 'Likely looking away'
      : record.reason === 'pocket_or_covered_estimate' ? 'Pocket or covered' : 'Likely passive use',
    GLANCE: 'Brief foreground use',
    NOT_IN_USE: 'Screen off or locked',
    USAGE_ONLY: 'Foreground time · attention unknown',
    UNKNOWN: UNCERTAIN,
  };
  const motion = asMap(record.motion);
  const sensors = asMap(record.sensorStatus);
  const positions: Record<string, string> = {
    face_up: 'Flat, screen facing up', face_down: 'Flat, screen facing down',
    upright: 'Phone upright', tilted: 'Phone tilted', unknown: 'Position settling',
  };
  const active = [
    ['accelerometerRegistered', 'Accelerometer'], ['gravityRegistered', 'Gravity'],
    ['gyroscopeRegistered', 'Gyroscope'], ['proximityRegistered', 'Proximity'],
    ['lightRegistered', 'Light'],
  ].filter(([key]) => sensors[key] === true).map(([, name]) => name);
  const historyWarning = sensors.error === 'attention_history_buffer_overflow' ? 'Some recent attention could not be saved'
    : sensors.error === 'attention_history_write_failed' ? 'Attention history storage unavailable' : undefined;
  const cameraReason = typeof record.cameraReason === 'string' ? record.cameraReason : record.source === 'camera' ? record.reason : undefined;
  const time = typeof record.timestampMs === 'number' && Number.isFinite(record.timestampMs) ? record.timestampMs : undefined;
  // Legacy payloads may omit a deadline, but receipt time must never renew their evidence.
  const deadline = record.validUntilMs === undefined ? time === undefined ? undefined : time + 2_000
    : typeof record.validUntilMs === 'number' && Number.isFinite(record.validUntilMs) ? record.validUntilMs : undefined;
  const claimsAttention = label === 'ATTENDED' || label === 'PASSIVE' || label === 'GLANCE';
  const validClaimSource = label !== 'ATTENDED' && label !== 'PASSIVE' ||
    ['camera', 'sensor_fusion', 'interaction', 'sensors'].includes(typeof record.source === 'string' ? record.source : '');
  const invalidTiming = (claimsAttention || record.validUntilMs !== undefined) &&
    (deadline === undefined || time === undefined || time < 0 || time > nowMs || deadline - time > 2_000 || deadline < time);
  const motionTime = record.motionTimestampMs === undefined ? time
    : typeof record.motionTimestampMs === 'number' && Number.isFinite(record.motionTimestampMs) ? record.motionTimestampMs : undefined;
  const motionDeadline = record.motionValidUntilMs === undefined ? deadline
    : typeof record.motionValidUntilMs === 'number' && Number.isFinite(record.motionValidUntilMs) ? record.motionValidUntilMs : undefined;
  const hasMotion = motion.reliable === true || motion.postureReliable === true;
  const invalidMotionTiming = hasMotion && (motionDeadline === undefined || motionTime === undefined || motionTime < 0 ||
    motionTime > nowMs || motionDeadline < motionTime || motionDeadline - motionTime > 2_000);
  const estimate = asMap(record.motionEstimate);
  const estimateTime = estimate.timestampMs;
  const estimateDeadline = estimate.validUntilMs;
  const motionEstimate = estimate.source === 'sensor_fusion' && typeof estimateTime === 'number' &&
    typeof estimateDeadline === 'number' && estimateTime >= 0 && estimateTime <= nowMs &&
    estimateDeadline > nowMs && estimateDeadline - estimateTime <= 2_000
    ? { label: estimate.label === 'ATTENDED' ? 'Likely in use'
      : estimate.label === 'PASSIVE' && estimate.reason === 'pocket_or_covered_estimate' ? 'Pocket or covered'
        : estimate.label === 'PASSIVE' ? 'Likely not in use' : UNCERTAIN,
    validUntilMs: estimateDeadline }
    : undefined;
  const live: AttentionLiveStatus = {
    label: labels[label] ?? labels.UNKNOWN,
    source,
    confidence: label === 'UNKNOWN' || !Object.hasOwn(labels, label) ? 0 : Math.min(1, finite(record.confidence)),
    reason: typeof record.reason === 'string' ? record.reason.replaceAll('_', ' ') : 'No fresh reading',
    phonePosition: motion.postureReliable === true && typeof motion.posture === 'string'
      ? positions[motion.posture] ?? 'Position unavailable' : 'Position unavailable',
    phoneTiltDegrees: motion.postureReliable === true && typeof motion.tiltDegrees === 'number' &&
      motion.tiltDegrees >= 0 && motion.tiltDegrees <= 180 ? Math.round(motion.tiltDegrees) : undefined,
    phoneMovement: motion.reliable === true ? motion.moving === true ? 'Moving' : motion.still === true ? 'Still' : 'Movement settling' : 'Motion unavailable',
    sensorSummary: [active.length > 0 ? active.join(' · ') : sensors.state === 'starting' ? 'Motion sensors starting' : 'No active motion sensors',
      historyWarning].filter(Boolean).join(' · '),
    cameraHint: (typeof cameraReason === 'string' ? gazeHints[cameraReason] : undefined) ??
      (record.calibrationStatus === 'uncalibrated_camera_position'
        ? 'This camera position uses the uncalibrated estimate. Your saved Personal gaze check is kept for its original position.'
        : undefined),
    validUntilMs: invalidTiming || !validClaimSource ? nowMs : deadline,
    motionValidUntilMs: invalidMotionTiming ? nowMs : hasMotion ? motionDeadline : undefined,
    cameraUncertain: (source === 'camera' && label === 'UNKNOWN' && !invalidTiming) ||
      (typeof record.cameraReason === 'string' && label !== 'NOT_IN_USE' && record.source !== 'calibration'),
    motionEstimate,
  };
  return expireAttentionLive(live, nowMs);
}

export function mapAttentionHistory(records: Record<string, unknown>[]): AttentionDay[] {
  return records.map((record) => {
    const foreground = finite(record.foregroundMs);
    const attended = Math.min(foreground, finite(record.attendedMs));
    const apps: AppAttention[] = Object.entries(map(record.appBreakdown)).map(([appPackage, value]) => {
      const aggregate = map(value);
      return {
        appPackage,
        app: appPackage,
        screenOnMin: finite(aggregate.screenOnMs) / 60_000,
        attendedMin: finite(aggregate.attendedMs) / 60_000,
        glanceMin: finite(aggregate.glanceMs) / 60_000,
        passiveMin: finite(aggregate.passiveMs) / 60_000,
      };
    }).sort((a, b) => b.screenOnMin - a.screenOnMin);
    const hourlyValues = record.hourlyMs;
    const hourly = Array.isArray(hourlyValues)
      ? Array.from({ length: 24 }, (_, index) => finite(hourlyValues[index]) / 60_000)
      : Array.from({ length: 24 }, () => 0);
    const date = new Date(finite(record.dayStartMs));
    return {
      date: `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`,
      screenOnMin: foreground / 60_000,
      attendedMin: attended / 60_000,
      classifiedMin: Math.min(foreground, attended + finite(record.glanceMs) + finite(record.passiveMs)) / 60_000,
      glances: 0,
      source: attentionSource(record.source),
      apps,
      hourly,
    };
  }).sort((a, b) => b.date.localeCompare(a.date));
}

export function summarizeAttention(days: AttentionDay[]): AttentionSummary {
  return days.reduce<AttentionSummary>((summary, day) => ({
    screenOnMin: summary.screenOnMin + day.screenOnMin,
    attendedMin: summary.attendedMin + day.attendedMin,
    classifiedMin: summary.classifiedMin + (day.classifiedMin ?? day.attendedMin),
    unknownMin: summary.unknownMin + Math.max(0, day.screenOnMin - (day.classifiedMin ?? day.attendedMin)),
    hourly: summary.hourly.map((value, index) => value + (day.hourly[index] ?? 0)),
    days: summary.days + 1,
  }), {
    screenOnMin: 0,
    attendedMin: 0,
    classifiedMin: 0,
    unknownMin: 0,
    hourly: Array.from({ length: 24 }, () => 0),
    days: 0,
  });
}
