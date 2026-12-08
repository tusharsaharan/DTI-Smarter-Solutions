import { describe, expect, it } from 'vitest';
import { attentionDisplayLabel, expireAttentionLive, mapAttentionHistory, mapAttentionLive, motionDisplayLabel, summarizeAttention } from './attentionContract';

describe('attention measurement presentation', () => {
  it('discloses history storage failures without changing fresh attention evidence', () => {
    for (const [error, warning] of [['attention_history_write_failed', 'Attention history storage unavailable'],
      ['attention_history_buffer_overflow', 'Some recent attention could not be saved']]) {
      const live = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .63, timestampMs: 1000, validUntilMs: 3000,
        sensorStatus: { accelerometerRegistered: true, error } }, 1500);
      expect(live.label).toBe('Likely looking at screen');
      expect(live.sensorSummary).toBe(`Accelerometer · ${warning}`);
    }
  });

  it('never presents an unknown direction as a fixed confidence percentage', () => {
    for (const label of ['UNKNOWN', 'unsupported']) {
      const live = mapAttentionLive({ source: 'camera', label, confidence: .15, timestampMs: 1000, validUntilMs: 3000 }, 1500);
      expect(live.confidence).toBe(0);
      expect(live.label).toBe('Attention uncertain');
    }
    const live = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .63, timestampMs: 1000, validUntilMs: 3000 }, 1500);
    expect(live.confidence).toBe(.63);
  });
  it('shows the camera-position fallback while preserving fresh gaze', () => {
    const live = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .63, timestampMs: 1000, validUntilMs: 3000,
      calibrationStatus: 'uncalibrated_camera_position' }, 1500);
    expect(live.label).toBe('Likely looking at screen');
    expect(live.cameraHint).toContain('uncalibrated estimate');
    expect(live.cameraHint).toContain('kept');
  });

  it('never presents sensor estimates as observed gaze', () => {
    const result = mapAttentionLive({ source: 'sensor_fusion', label: 'ATTENDED', confidence: .45, timestampMs: Date.now() });
    expect(result.label).toBe('Interaction suggests attention');
    expect(result.source).toBe('sensors');
    expect(mapAttentionLive({ source: 'camera', label: 'ATTENDED', timestampMs: Date.now() }).label).toBe('Likely looking at screen');
  });

  it('maps native app and hourly aggregates without inventing missing data', () => {
    const [day] = mapAttentionHistory([{
      dayStartMs: 0,
      foregroundMs: 120_000,
      attendedMs: 60_000,
      source: 'mixed',
      appBreakdown: {
        'com.example.reader': {
          screenOnMs: 90_000,
          attendedMs: 45_000,
          glanceMs: 15_000,
          passiveMs: 0,
        },
      },
      hourlyMs: [60_000, 30_000],
    }]);

    expect(day.apps).toEqual([{
      appPackage: 'com.example.reader',
      app: 'com.example.reader',
      screenOnMin: 1.5,
      attendedMin: 0.75,
      glanceMin: 0.25,
      passiveMin: 0,
    }]);
    expect(day.hourly.slice(0, 3)).toEqual([1, 0.5, 0]);
  });
  it('preserves mixed measurements and clamps invalid totals', () => {
    const [day] = mapAttentionHistory([{ dayStartMs: 0, foregroundMs: 60_000, attendedMs: 90_000, source: 'mixed' }]);
    expect(day.source).toBe('mixed');
    expect(day.attendedMin).toBe(1);
    expect(day.classifiedMin).toBe(1);
  });
  it('keeps missing or invalid readings uncertain', () => {
    expect(mapAttentionLive({ label: 'new_label', confidence: NaN }).label).toBe('Attention uncertain');
    expect(mapAttentionLive({ confidence: Infinity }).confidence).toBe(0);
    expect(mapAttentionHistory([{ foregroundMs: NaN, source: 'camera_frame' }])[0].source).toBe('usage');
  });
  it('shows phone posture separately without inferring held or attended', () => {
    for (const [posture, label] of [['face_up', 'Flat, screen facing up'], ['face_down', 'Flat, screen facing down'], ['upright', 'Phone upright'], ['tilted', 'Phone tilted']]) {
      const result = mapAttentionLive({ label: 'UNKNOWN', source: 'sensor_fusion', timestampMs: Date.now(), motion: { reliable: true, postureReliable: true, posture, moving: false, still: true } });
      expect(result.phonePosition).toBe(label);
      expect(result.phoneMovement).toBe('Still');
      expect(result.label).toBe('Attention uncertain');
    }
    expect(mapAttentionLive({ motion: { postureReliable: false, posture: 'face_down' } }).phonePosition).toBe('Position unavailable');
  });
  it('explains camera uncertainty while preserving an honest interaction fallback', () => {
    const result = mapAttentionLive({ source: 'sensor_fusion', label: 'ATTENDED', timestampMs: Date.now(), cameraReason: 'downward_gaze_needs_personal_check',
      sensorStatus: { accelerometerAvailable: true, accelerometerRegistered: true, gyroscopeAvailable: false, gravityAvailable: true, gravityRegistered: true } });
    expect(result.source).toBe('sensors');
    expect(result.label).toBe('Interaction suggests attention');
    expect(result.cameraHint).toContain('lower screen');
    expect(result.sensorSummary).toBe('Accelerometer · Gravity');
  });
  it('does not claim available but unregistered sensors are active, or ambiguous movement is still', () => {
    const live = mapAttentionLive({ timestampMs: Date.now(), sensorStatus: { accelerometerAvailable: true, accelerometerRegistered: false,
      gravityAvailable: true, gyroscopeAvailable: true }, motion: { reliable: true, moving: false, still: false } });
    expect(live.sensorSummary).toBe('No active motion sensors');
    expect(live.phoneMovement).toBe('Movement settling');
    expect(mapAttentionLive({ sensorStatus: { state: 'starting' } }).sensorSummary).toBe('Motion sensors starting');
  });
  it('expires labels and position without retaining stale looking evidence', () => {
    const live = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .7, timestampMs: 1000, validUntilMs: 3000,
      motion: { reliable: true, postureReliable: true, posture: 'upright' } }, 1500);
    expect(live.label).toBe('Likely looking at screen');
    expect(expireAttentionLive(live, 2999)).toBe(live);
    const stale = expireAttentionLive(live, 3000);
    expect(stale.label).toBe('Attention uncertain');
    expect(stale.confidence).toBe(0);
    expect(stale.phonePosition).toBe('Position unavailable');
  });
  it('rejects malformed, future and excessively renewed observation deadlines', () => {
    for (const timing of [
      { timestampMs: 1000, validUntilMs: 999 }, { timestampMs: 1000, validUntilMs: 4000 },
      { timestampMs: 2000, validUntilMs: 3000 }, { timestampMs: 1000, validUntilMs: Infinity },
      { validUntilMs: 3000 },
    ]) expect(mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .7, ...timing }, 1500).confidence).toBe(0);
  });
  it('bounds legacy claims by their original observation time and rejects claims without it', () => {
    const live = mapAttentionLive({ source: 'camera', label: 'ATTENDED', timestampMs: 1000, confidence: .7 }, 1500);
    expect(live.validUntilMs).toBe(3000);
    expect(live.label).toBe('Likely looking at screen');
    expect(expireAttentionLive(live, 3000).confidence).toBe(0);
    expect(mapAttentionLive({ source: 'camera', label: 'ATTENDED', timestampMs: 1000, confidence: .7 }, 3001).label).toBe('Attention uncertain');
    expect(mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .7 }, 1500).label).toBe('Attention uncertain');
  });
  it('expires phone position independently from camera evidence in both directions', () => {
    const freshGaze = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .7, timestampMs: 2000, validUntilMs: 4000,
      motionTimestampMs: 1000, motionValidUntilMs: 3000, motion: { reliable: true, postureReliable: true, posture: 'upright' } }, 2500);
    const staleMotion = expireAttentionLive(freshGaze, 3000);
    expect(staleMotion.label).toBe('Likely looking at screen');
    expect(staleMotion.phonePosition).toBe('Position unavailable');
    const freshMotion = mapAttentionLive({ source: 'camera', label: 'ATTENDED', confidence: .7, timestampMs: 1000, validUntilMs: 3000,
      motionTimestampMs: 2000, motionValidUntilMs: 4000, motion: { reliable: true, postureReliable: true, posture: 'upright' } }, 2500);
    const staleGaze = expireAttentionLive(freshMotion, 3000);
    expect(staleGaze.label).toBe('Attention uncertain');
    expect(staleGaze.phonePosition).toBe('Phone upright');
    expect(expireAttentionLive(staleGaze, 4000).phonePosition).toBe('Position unavailable');
  });
  it('rejects motion claims with missing, malformed or renewed timing', () => {
    const motion = { reliable: true, postureReliable: true, posture: 'face_down' };
    for (const timing of [{}, { motionTimestampMs: 1000, motionValidUntilMs: 5000 },
      { motionTimestampMs: 2000, motionValidUntilMs: 3000 }, { motionTimestampMs: 1000, motionValidUntilMs: Infinity }]) {
      expect(mapAttentionLive({ motion, ...timing }, 1500).phonePosition).toBe('Position unavailable');
    }
  });
  it('shows a separate motion estimate with its own expiry when the camera has a result', () => {
    const estimate = { label: 'PASSIVE', source: 'sensor_fusion', reason: 'pocket_or_covered_estimate',
      timestampMs: 1000, validUntilMs: 2500 };
    const camera = { label: 'ATTENDED', source: 'camera', confidence: .8, timestampMs: 1500, validUntilMs: 3500 };
    const live = mapAttentionLive({ ...camera, motionEstimate: estimate }, 1600);
    expect(attentionDisplayLabel(live)).toBe('Likely looking at screen');
    expect(live.motionEstimate?.label).toBe('Pocket or covered');
    expect(expireAttentionLive(live, 2500).motionEstimate).toBeUndefined();
    expect(attentionDisplayLabel(expireAttentionLive(live, 2500))).toBe('Likely looking at screen');
    expect(mapAttentionLive({ ...camera, motionEstimate: { ...estimate, validUntilMs: 3500 } }, 1600).motionEstimate).toBeUndefined();
  });
  it('shows the tested reading angles without turning orientation into attended time', () => {
    const record = { source: 'sensor_fusion', label: 'UNKNOWN', timestampMs: 1000, validUntilMs: 3000 };
    for (const tiltDegrees of [52, 68, 124]) {
      const live = mapAttentionLive({ ...record, motion: {
        reliable: true, postureReliable: true, posture: tiltDegrees === 68 ? 'upright' : 'tilted', tiltDegrees,
      } }, 1500);
      expect(motionDisplayLabel(live)).toBe(`Reading angle · ${tiltDegrees}°`);
      expect(live.label).toBe('Attention uncertain');
      expect(motionDisplayLabel(expireAttentionLive(live, 3000))).toBe('Waiting for motion');
    }
    const flat = mapAttentionLive({ ...record, motion: {
      reliable: true, postureReliable: true, posture: 'face_up', tiltDegrees: 9,
    } }, 1500);
    expect(motionDisplayLabel(flat)).toBe('Flat, screen facing up');
  });
  it('never treats raw camera frames or foreground-only usage as attention', () => {
    for (const source of ['camera_frame', 'usage_stats', undefined]) {
      expect(mapAttentionLive({ source, label: 'ATTENDED', confidence: .7, timestampMs: 1000 }, 1500).label).toBe('Attention uncertain');
    }
    expect(mapAttentionLive({ source: 'usage_stats', label: 'GLANCE', timestampMs: 1000 }, 1500).label).toBe('Brief foreground use');
  });

  it('sums durations before deriving a weekly view', () => {
    const days = mapAttentionHistory([
      { dayStartMs: 0, foregroundMs: 60_000, attendedMs: 30_000, source: 'camera', hourlyMs: [30_000] },
      { dayStartMs: 86_400_000, foregroundMs: 120_000, attendedMs: 60_000, source: 'sensors', hourlyMs: [60_000] },
    ]);
    expect(summarizeAttention(days)).toMatchObject({
      screenOnMin: 3,
      attendedMin: 1.5,
      classifiedMin: 1.5,
      unknownMin: 1.5,
      days: 2,
    });
    expect(summarizeAttention(days).hourly[0]).toBe(1.5);
  });
});
