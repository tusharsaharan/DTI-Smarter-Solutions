import { useEffect, useMemo, useState } from 'react';
import { Platform, View, useWindowDimensions } from 'react-native';
import { Canvas, Circle, Path, Skia } from '@shopify/react-native-skia';
import { Headphones, Minus, Mic, MicOff, Plus, Volume2 } from 'lucide-react-native';
import { router } from 'expo-router';
import { control, layout, radius, space, useTheme } from '@/theme';
import { Card, EmptyState, PressableScale, PrivacyCard, Reveal, Row, Screen, SectionHeader, Sparkline, Switch, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { AmbientProfiles } from '@/components/AmbientProfiles';
import { setState, useAttune } from '@/state/store';
import { openPermissionSettings, permissionList, requestMicrophone, requestPostNotifications } from '@/state/permissionInfo';
import { haptic } from '@/lib/haptics';
import { percent } from '@/lib/format';
import type { NoiseEnvironment } from '@/state/types';
import { getAttuneNative } from '../../../modules/attune-native';

const ENV_LABEL: Record<NoiseEnvironment, string> = {
  quiet: 'Quiet room',
  conversation: 'Conversation',
  street: 'Street',
  transit: 'Transit',
  music: 'Music',
  unknown: 'Environment not classified',
};

const DB_LO = 30;
const DB_HI = 90;
const QUIET_LEVEL = 38;
const LOUD_LEVEL = 78;
const mic = permissionList.find((p) => p.key === 'microphone')!;

function ambientStatus(sample: { reason?: string; confidence?: number | null; source?: string }) {
  const reason = sample.reason ?? '';
  if (reason.includes('volume_warning_unavailable')) return 'Ringer held because the warning could not be shown.';
  if (reason.includes('volume_reduction_stopped')) return 'Ringer reduction cancelled.';
  if (reason.includes('context_volume_reduced')) return 'Ringer lowered for your timetable or saved place.';
  if (reason.includes('context_ringer_held')) return 'Ringer held during class or near your saved place.';
  if (reason.includes('microphone_clipping') || reason.includes('microphone_signal_flat')) return 'Microphone reading unavailable. Ringer held.';
  if (reason.includes('background_unobservable')) return 'Background obscured by speech. Ringer held.';
  if (reason.includes('protected_context_speech')) return 'Speech detected in a protected context. Ringer held.';
  if (reason.includes('awaiting_noise_confirmation')) return 'Checking whether the noise change persists.';
  const voiceMasked = reason.includes('speech_masked') || reason.includes('protected_context_speech');
  const confidence = typeof sample.confidence === 'number' ? ` · ${Math.round(sample.confidence * 100)}% evidence confidence` : '';
  if (voiceMasked) return `Speech detected · using the non-speech background floor${confidence}`;
  if (reason.includes('low_background_floor')) return `Background noise only${confidence}`;
  if (sample.source === 'microphone_acoustic_features' || sample.source === 'microphone') return `On-device acoustic features${confidence}`;
  return `Source unavailable${confidence}`;
}

export default function VolumeScreen() {
  const { c, feature } = useTheme();
  const accent = feature('volume');
  const { width } = useWindowDimensions();
  const samples = useAttune((s) => s.volume);
  const micStatus = useAttune((s) => s.permissions.microphone);
  const notificationStatus = useAttune((s) => s.permissions.postNotifications);
  const volumeStatus = useAttune((s) => s.features.volume);
  const [minVol, setMinVol] = useState(0.15);
  const [maxVol, setMaxVol] = useState(0.9);
  const [leaveHeadphones, setLeaveHeadphones] = useState(true);
  const [allowTimetableOnly, setAllowTimetableOnly] = useState<boolean | null>(null);

  useEffect(() => {
    const native = getAttuneNative();
    if (!native) return;
    void native.getAmbientConfig().then((config) => {
      if (typeof config.minVolumeFraction === 'number') setMinVol(config.minVolumeFraction);
      if (typeof config.maxVolumeFraction === 'number') setMaxVol(config.maxVolumeFraction);
      if (typeof config.leaveHeadphonesAlone === 'boolean') setLeaveHeadphones(config.leaveHeadphonesAlone);
      if (typeof config.allowTimetableOnly === 'boolean' && native.setAmbientTimetableOnly) {
        setAllowTimetableOnly(config.allowTimetableOnly);
      }
    }).catch(() => {});
  }, []);

  const saveConfig = async (nextMin: number, nextMax: number, nextHeadphones: boolean) => {
    const native = getAttuneNative();
    if (!native) return true;
    const saved = await native.setAmbientConfig(nextMin, nextMax, nextHeadphones).catch(() => false);
    if (!saved) {
      setMinVol(minVol);
      setMaxVol(maxVol);
      setLeaveHeadphones(leaveHeadphones);
    }
    return saved;
  };

  const last = samples.length ? samples[samples.length - 1] : null;
  const lastLevel = micStatus === 'granted' && last && !last.reason?.includes('background_unobservable') ? last.db : null;
  const readableSamples = samples.filter((sample) => !sample.reason?.includes('background_unobservable'));
  const inner = Math.min(width, layout.maxContent + layout.gutter * 2) - layout.gutter * 2 - layout.cardPadding * 2 - control.hairline * 2;

  return (
    <Screen
      compact
      title="Ambient Volume"
      back
      bottomInset={space[4]}
      hero={
        <FeatureHero feature="volume" onGrant={() => volumeStatus.missing.includes('postNotifications')
          ? void requestPostNotifications() : openPermissionSettings(mic)}>
          {micStatus !== 'denied' && (
          <View style={{ marginTop: space[4], gap: space[2] }}>
            <View style={{ flexDirection: 'row', alignItems: 'baseline', gap: space[2] }}>
              <Text
                variant="statLarge"
                tabular
                color={lastLevel !== null ? accent.text : c.textTertiary}
              >
                {lastLevel !== null ? Math.round(lastLevel) : '--'}
              </Text>
              <Text variant="bodyMedium" tone="tertiary">
                Relative noise level
              </Text>
            </View>
            <Text variant="bodyMedium" tone="secondary">
              {lastLevel !== null && last ? `${ENV_LABEL[last.environment]} · ringer ${percent(last.ringVolume)}` : last ? `Ringer ${percent(last.ringVolume)}` : 'No noise reading yet'}
            </Text>
            <Text variant="caption" tone="tertiary" style={{ marginTop: space[1] }}>
              {last ? ambientStatus(last) : 'One-second samples. Raw audio is never saved.'}
            </Text>
          </View>
          )}
        </FeatureHero>
      }
    >
      {micStatus === 'denied' && (
        <Reveal index={1}>
          <Card tint={accent.soft}>
            <View style={{ flexDirection: 'row', gap: space[3], alignItems: 'flex-start' }}>
              <MicOff size={control.icon} color={accent.text} strokeWidth={control.stroke} />
              <View style={{ flex: 1, minWidth: 0, gap: space[2] }}>
                <Text variant="bodyMedium">{volumeStatus.mode === 'reduced' ? 'Context Mode' : 'Microphone access is off'}</Text>
                <Text variant="callout" tone="secondary">
                  Live noise measurement is off. Timetable and saved-place rules use the quiet ringer level. Scheduled profiles still work.
                </Text>
              </View>
            </View>
            {volumeStatus.enabled && (
              <Row title="Enable live noise measurement" last onPress={() => {
                void requestMicrophone().then(async (result) => {
                  if (result !== 'granted') return;
                  setState((state) => ({ permissions: { ...state.permissions, microphone: 'granted' } }));
                  await getAttuneNative()?.startService('ambient');
                }).catch(() => {});
              }} />
            )}
          </Card>
        </Reveal>
      )}

      {Platform.OS === 'android' && (
        <Card>
          <Text variant="title3">Class time and saved place</Text>
          <Text variant="callout" tone="secondary" style={{ marginVertical: space[2] }}>
            Ambient Volume uses your reviewed timetable and saved place from Smart Focus. A notification gives you five seconds to tap Stop before the ringer is lowered.
          </Text>
          {allowTimetableOnly !== null && (
            <Row title="Use timetable without location"
              subtitle="Apply class times when the saved place cannot be confirmed."
              trailing={<Switch value={allowTimetableOnly} color={accent.base} accessibilityLabel="Use timetable without location"
                onChange={(value) => {
                  void getAttuneNative()?.setAmbientTimetableOnly?.(value)
                    .then((saved) => { if (saved) setAllowTimetableOnly(value); }).catch(() => {});
                }} />} />
          )}
          <Row title="Manage timetable and saved place" onPress={() => router.push('/feature/focus')} last={notificationStatus === 'granted'} />
          {notificationStatus !== 'granted' && (
            <Row title="Allow warning notifications" subtitle="Required before automatic class or place reductions"
              onPress={() => void requestPostNotifications()} last />
          )}
        </Card>
      )}

      <SectionHeader title="Noise and ringer" />
      <Reveal index={2}>
        <Card>
          {Platform.OS !== 'web' && readableSamples.length > 1 ? (
            <View accessible accessibilityLabel="Noise level over time with the ringer volume line">
              <View style={{ width: inner, height: 120 }}>
                <Sparkline data={readableSamples.map((s) => s.db)} width={inner} height={120} color={c.chart.primary} min={DB_LO} max={DB_HI} />
                <View style={{ position: 'absolute' }}>
                  <Sparkline data={readableSamples.map((s) => s.ringVolume)} width={inner} height={120} color={c.chart.secondary} min={0} max={1} fill={false} strokeWidth={control.chart.secondaryStroke} />
                </View>
              </View>
              <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[4], marginTop: space[3] }}>
                <Key color={c.chart.primary} label="Room noise" />
                <Key color={c.chart.secondary} label="Ringer level" />
              </View>
            </View>
          ) : (
            <EmptyState
              icon={<Mic size={control.iconLarge} color={accent.text} strokeWidth={control.stroke} />}
              title="No readings yet"
            />
          )}
        </Card>
      </Reveal>

      <SectionHeader title="Noise to volume" />
      <Reveal index={3}>
        <Card>
          {Platform.OS === 'web' ? (
            <Text variant="callout" tone="secondary">
              Ringer range: {percent(minVol)} in quieter settings to {percent(maxVol)} in louder settings. Live sensing and ringer changes require the Android app.
            </Text>
          ) : (
            <CurveView width={inner} min={minVol} max={maxVol} now={lastLevel} color={c.chart.primary} />
          )}

        </Card>
      </Reveal>

      <Reveal index={4}>
        <Card>
          <Stepper label="Minimum ringer" value={minVol} lo={0.05} hi={maxVol - 0.05} onChange={(next) => { setMinVol(next); void saveConfig(next, maxVol, leaveHeadphones); }} color={accent.text} />
          <View style={{ height: control.hairline, backgroundColor: c.border, marginVertical: space[6] }} />
          <Stepper label="Maximum ringer" value={maxVol} lo={minVol + 0.05} hi={1} onChange={(next) => { setMaxVol(next); void saveConfig(minVol, next, leaveHeadphones); }} color={accent.text} />
        </Card>
      </Reveal>

      <Reveal index={5}>
        <Card>
          <Row
            last
            icon={<Headphones size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />}
            title="Keep headphone volume unchanged"
            trailing={<Switch value={leaveHeadphones} onChange={(next) => { setLeaveHeadphones(next); void saveConfig(minVol, maxVol, next); }} color={accent.base} accessibilityLabel="Leave volume alone with headphones" />}
          />
        </Card>
      </Reveal>

      <Reveal index={6}>
        <AmbientProfiles />
      </Reveal>

      <Reveal index={7}>
        <PrivacyCard
          senses="Room loudness, reviewed class times and whether you are near your saved place."
          stays="Relative noise, environment estimates and decision reasons stay on this phone. Volume history does not store coordinates or class titles."
          never="Recordings, transcripts, voiceprints, speaker identity or anything anyone said."
        />
      </Reveal>
    </Screen>
  );
}

function Key({ color, label }: { color: string; label: string }) {
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[2] }}>
      <View style={{ width: space[4], height: space[1], borderRadius: radius.pill, backgroundColor: color }} />
      <Text variant="caption" tone="secondary">
        {label}
      </Text>
    </View>
  );
}

function Stepper({ label, value, lo, hi, onChange, color }: { label: string; value: number; lo: number; hi: number; onChange: (v: number) => void; color: string }) {
  const { c } = useTheme();
  const step = (d: number) => {
    const next = Math.round(Math.min(hi, Math.max(lo, value + d)) * 100) / 100;
    if (next !== value) {
      haptic.tap();
      onChange(next);
    }
  };
  const btn = { width: control.touchTarget, height: control.touchTarget, borderRadius: radius.pill, backgroundColor: c.surfaceRaised, borderWidth: control.hairline, borderColor: c.borderStrong, alignItems: 'center', justifyContent: 'center' } as const;
  return (
    <View style={{ gap: space[4] }}>
      <Text variant="bodyMedium">{label}</Text>
      <View style={{ flexDirection: 'row', alignSelf: 'flex-end', alignItems: 'center', gap: space[4] }}>
        <PressableScale accessibilityLabel={`Decrease ${label}`} haptics={false} onPress={() => step(-0.05)} style={btn}>
          <Minus size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />
        </PressableScale>
        <Text variant="statCompact" color={color} tabular style={{ minWidth: space[10], textAlign: 'center' }} accessibilityLiveRegion="polite">
          {percent(value)}
        </Text>
        <PressableScale accessibilityLabel={`Increase ${label}`} haptics={false} onPress={() => step(0.05)} style={btn}>
          <Plus size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />
        </PressableScale>
      </View>
    </View>
  );
}

function CurveView({ width, min, max, now, color }: { width: number; min: number; max: number; now: number | null; color: string }) {
  const { c } = useTheme();
  const H = control.chart.curve.height;
  const pad = control.chart.curve.padding;
  const X = (db: number) => pad + ((db - DB_LO) / (DB_HI - DB_LO)) * (width - pad * 2);
  const Y = (v: number) => H - pad - v * (H - pad * 2);
  const vol = (db: number) => min + (max - min) * Math.min(1, Math.max(0, (db - QUIET_LEVEL) / (LOUD_LEVEL - QUIET_LEVEL)));

  const path = useMemo(() => {
    const p = Skia.PathBuilder.Make();
    for (let db = DB_LO; db <= DB_HI; db += 2) {
      if (db === DB_LO) p.moveTo(X(db), Y(vol(db)));
      else p.lineTo(X(db), Y(vol(db)));
    }
    return p.build();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [width, min, max]);

  const floor = useMemo(() => Skia.PathBuilder.Make().moveTo(pad, H - pad).lineTo(width - pad, H - pad).build(), [width, H, pad]);

  return (
    <View accessible accessibilityLabel={`Ringer ranges from ${percent(min)} in quiet rooms to ${percent(max)} in loud places`}>
      <Canvas style={{ width, height: H }}>
        <Path path={floor} style="stroke" strokeWidth={control.hairline} color={c.border} />
        <Path path={path} style="stroke" strokeWidth={control.chart.curve.stroke} color={color} strokeCap="round" strokeJoin="round" />
        <Circle cx={X(DB_LO)} cy={Y(min)} r={control.chart.curve.haloRadius} color={c.bg} />
        <Circle cx={X(DB_LO)} cy={Y(min)} r={control.chart.curve.markerRadius} color={color} />
        <Circle cx={X(DB_HI)} cy={Y(max)} r={control.chart.curve.haloRadius} color={c.bg} />
        <Circle cx={X(DB_HI)} cy={Y(max)} r={control.chart.curve.markerRadius} color={color} />
        {now !== null && <Circle cx={X(Math.min(DB_HI, Math.max(DB_LO, now)))} cy={Y(vol(now))} r={control.chart.curve.currentRadius} color={c.text} />}
      </Canvas>
      <View style={{ flexDirection: 'row', justifyContent: 'space-between' }}>
        <Text variant="caption" tone="tertiary">
          Lower noise
        </Text>
        <Volume2 size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
        <Text variant="caption" tone="tertiary">
          Higher noise
        </Text>
      </View>
    </View>
  );
}
