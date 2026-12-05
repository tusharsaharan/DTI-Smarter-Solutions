import { useCallback, useEffect, useState } from 'react';
import { Alert, TextInput, View, useWindowDimensions } from 'react-native';
import { CalendarClock, Minus, Plus } from 'lucide-react-native';
import { control, radius, space, type, useTheme } from '@/theme';
import { Button, Card, Chip, EmptyState, PressableScale, SectionHeader, Switch, Text } from '@/ui';
import { useAttune } from '@/state/store';
import { haptic } from '@/lib/haptics';
import { clock, percent } from '@/lib/format';
import { structuredInputMinWidth } from '@/ui/numeralVariant';
import { newVolumeProfileId, parseMinute, profileWindowLabel, resolveVolumeProfile, MAX_PROFILE_NAME,
  MAX_PROFILE_PRIORITY, WEEKDAY_LABELS, formatMinute, volumeProfileError, weekdaySummary, type ActiveVolumeProfile } from '@/state/volumeProfiles';
import { removeVolumeProfile, setVolumeProfileEnabled, upsertVolumeProfile } from '@/state/volumeProfileActions';
import { ambientProfileHeadline, ambientProfileResultText } from '@/state/ambientProfileStatus';
import type { VolumeProfile } from '@/state/types';
import { getAttuneNative, type NativeAmbientProfileStatus } from '../../modules/attune-native';

interface Draft {
  id: string;
  name: string;
  targetVolumeFraction: number;
  enabled: boolean;
  weekdays: number[];
  start: string;
  end: string;
  priority: number;
}

const fromProfile = (profile: VolumeProfile): Draft => ({
  id: profile.id,
  name: profile.name,
  targetVolumeFraction: profile.targetVolumeFraction,
  enabled: profile.enabled,
  weekdays: [...profile.weekdays],
  start: formatMinute(profile.startMinute),
  end: formatMinute(profile.endMinute),
  priority: profile.priority,
});

/** Saved profiles, a local-time preview and the native scheduler's real status. */
export function AmbientProfiles() {
  const { feature } = useTheme();
  const accent = feature('volume');
  const profiles = useAttune((state) => state.volumeProfiles);
  const [now, setNow] = useState(() => new Date());
  const [draft, setDraft] = useState<Draft | null>(null);
  const [isNew, setIsNew] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [status, setStatus] = useState<NativeAmbientProfileStatus | null>(null);

  const refreshStatus = useCallback(() => {
    const native = getAttuneNative();
    // An OTA JS update can run before the new native method ships.
    if (!native || typeof native.getAmbientVolumeStatus !== 'function') return;
    void native.getAmbientVolumeStatus().then(setStatus).catch(() => {});
  }, []);

  useEffect(() => {
    const timer = setInterval(() => {
      setNow(new Date());
      refreshStatus();
    }, 30000);
    return () => clearInterval(timer);
  }, [refreshStatus]);

  useEffect(() => {
    refreshStatus();
  }, [profiles, refreshStatus]);

  useEffect(() => {
    const native = getAttuneNative();
    if (!native || typeof native.addListener !== 'function') return;
    const subscription = native.addListener('onNativeStatusChanged', () => refreshStatus());
    return () => subscription.remove();
  }, [refreshStatus]);

  const active = resolveVolumeProfile(profiles, now);
  const patch = (update: Partial<Draft>) => setDraft((current) => current ? { ...current, ...update } : current);

  const startNew = () => {
    setDraft({
      id: newVolumeProfileId(profiles),
      name: '',
      targetVolumeFraction: 0.5,
      enabled: true,
      weekdays: [1, 2, 3, 4, 5],
      start: '09:00',
      end: '17:00',
      priority: 0,
    });
    setIsNew(true);
    setError(null);
    setMessage(null);
  };

  const startEdit = (profile: VolumeProfile) => {
    setDraft(fromProfile(profile));
    setIsNew(false);
    setError(null);
    setMessage(null);
  };

  const cancel = () => {
    setDraft(null);
    setError(null);
  };

  const save = () => {
    if (!draft) return;
    const startMinute = parseMinute(draft.start);
    const endMinute = parseMinute(draft.end);
    if (Number.isNaN(startMinute) || Number.isNaN(endMinute)) {
      setError(volumeProfileError('invalid_time'));
      haptic.warn();
      return;
    }
    const profile: VolumeProfile = {
      id: draft.id,
      name: draft.name,
      targetVolumeFraction: draft.targetVolumeFraction,
      enabled: draft.enabled,
      weekdays: draft.weekdays,
      startMinute,
      endMinute,
      priority: draft.priority,
    };
    const failure = upsertVolumeProfile(profile);
    if (failure) {
      setError(volumeProfileError(failure));
      haptic.warn();
      return;
    }
    haptic.success();
    setDraft(null);
    setError(null);
    setMessage(isNew ? 'Profile saved on this phone. It applies during its window.'
      : 'Profile updated on this phone.');
  };

  const toggleDay = (day: number) => setDraft((current) => {
    if (!current) return current;
    const weekdays = current.weekdays.includes(day)
      ? current.weekdays.filter((value) => value !== day)
      : [...current.weekdays, day].sort((a, b) => a - b);
    return { ...current, weekdays };
  });

  const confirmRemove = (profile: VolumeProfile) => Alert.alert('Delete profile?',
    `Remove "${profile.name}" from this phone?`, [
      { text: 'Keep', style: 'cancel' },
      {
        text: 'Delete',
        style: 'destructive',
        onPress: () => {
          removeVolumeProfile(profile.id);
          if (draft?.id === profile.id) setDraft(null);
          setMessage('Profile deleted from this phone.');
          haptic.toggle();
        },
      },
    ]);

  const editor = draft ? <Card tint={accent.soft}>
    <View style={{ gap: space[4] }}>
      <Text variant="title3">{isNew ? 'New profile' : 'Edit profile'}</Text>
      <Input label="Profile name" value={draft.name} maxLength={MAX_PROFILE_NAME} capitalize="words"
        onChangeText={(name) => patch({ name })} />
      <ValueStepper label="Target ringer" value={draft.targetVolumeFraction} lo={0} hi={1} step={0.05}
        display={percent(draft.targetVolumeFraction)} color={accent.text}
        onChange={(targetVolumeFraction) => patch({ targetVolumeFraction })} />
      <View style={{ gap: space[2] }}>
        <Text variant="calloutMedium">Days</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
          {WEEKDAY_LABELS.map((label, index) => {
            const day = index + 1;
            return <DayChoice key={label} day={label} selected={draft.weekdays.includes(day)}
              onPress={() => toggleDay(day)} />;
          })}
        </View>
      </View>
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[3] }}>
        <Input label="Start (24-hour)" value={draft.start} maxLength={5} onChangeText={(start) => patch({ start })} />
        <Input label="End (24-hour)" value={draft.end} maxLength={5} onChangeText={(end) => patch({ end })} />
      </View>
      <Text variant="callout" tone="secondary">
        If the end is earlier than the start, the profile runs overnight into the next day.
      </Text>
      <ValueStepper label="Priority (higher wins)" value={draft.priority} lo={0} hi={MAX_PROFILE_PRIORITY} step={1}
        display={String(draft.priority)} color={accent.text}
        onChange={(priority) => patch({ priority })} />
      {error ? <Text variant="callout" tone="danger" accessibilityLiveRegion="polite">{error}</Text> : null}
      <Button label="Save profile" color={accent.base} onPress={save} />
      <Button label="Cancel" variant="ghost" onPress={cancel} />
    </View>
  </Card> : null;

  return <View style={{ gap: space[4] }}>
    <SectionHeader title="Scheduled profiles" action={draft ? undefined : 'Add'} onAction={draft ? undefined : startNew} />
    <Card>
      <View style={{ gap: space[4] }}>
        <Preview active={active} />
        <SchedulingStatus status={status} profiles={profiles} />
        <Text variant="callout" tone="secondary">
          Profiles change only the ring volume, on schedule, on this phone. Silent and vibrate modes
          and connected-headphone volume are left alone.
        </Text>
        {message ? <Text variant="callout" tone="secondary" accessibilityLiveRegion="polite">{message}</Text> : null}
      </View>
    </Card>

    {isNew ? editor : null}

    {!profiles.length && !draft ? <Card>
      <EmptyState
        icon={<CalendarClock size={control.iconLarge} color={accent.text} strokeWidth={control.stroke} />}
        title="No scheduled profiles"
        body="Save a ringer level for a class block, study time or the weekend. Add one profile at a time."
        action={<Button label="Add a profile" onPress={startNew} />}
      />
    </Card> : null}

    {profiles.map((profile) => draft && !isNew && draft.id === profile.id
      ? <View key={profile.id}>{editor}</View>
      : <Card key={profile.id}>
      <View style={{ gap: space[3] }}>
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[3] }}>
          <View style={{ flex: 1, minWidth: 0, gap: space[1] }}>
            <Text variant="bodyMedium">{profile.name}</Text>
            <Text variant="callout" tone="secondary">{weekdaySummary(profile.weekdays)} · {profileWindowLabel(profile)}</Text>
          </View>
          <Switch value={profile.enabled} color={accent.base}
            accessibilityLabel={`${profile.enabled ? 'Disable' : 'Enable'} ${profile.name}`}
            onChange={(enabled) => { setVolumeProfileEnabled(profile.id, enabled); haptic.toggle(); }} />
        </View>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
          <Chip label={`${percent(profile.targetVolumeFraction)} ringer`} />
          {profile.priority > 0 ? <Chip label={`Priority ${profile.priority}`} /> : null}
          {profile.endMinute < profile.startMinute ? <Chip label="Overnight" /> : null}
        </View>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
          <Button label="Edit" variant="secondary" onPress={() => startEdit(profile)} />
          <Button label="Delete" variant="ghost" onPress={() => confirmRemove(profile)} />
        </View>
      </View>
    </Card>)}

  </View>;
}

function Preview({ active }: { active: ActiveVolumeProfile | null }) {
  if (!active) return <Text variant="bodyMedium">No profile is scheduled right now</Text>;
  return <View style={{ gap: space[2] }}>
    <Text variant="bodyMedium">Scheduled now: {active.profile.name}</Text>
    <Text variant="callout" tone="secondary">
      {percent(active.profile.targetVolumeFraction)} ringer until {clock(active.endAt)}. Attune applies
      this on schedule while the profile is enabled.
    </Text>
  </View>;
}

function SchedulingStatus({ status, profiles }: { status: NativeAmbientProfileStatus | null; profiles: VolumeProfile[] }) {
  if (!status) return null;
  const headline = status.activeProfileId ? ambientProfileHeadline(status, profiles) : null;
  const result = ambientProfileResultText(status.lastResult);
  return <View style={{ gap: space[2] }}>
    {headline ? (
      <Text variant="callout" tone="secondary" accessibilityLiveRegion="polite">{headline}</Text>
    ) : null}
    {status.activeProfileId && result ? <Text variant="callout" tone="secondary">{result}</Text> : null}
    <Text variant="caption" tone="tertiary">
      {status.nextBoundaryAtMs ? `Next change ${clock(status.nextBoundaryAtMs)}` : 'No upcoming window'}
      {status.armed ? ' · alarm armed' : ' · alarm not armed'}
    </Text>
    <Text variant="caption" tone="tertiary">
      Explicit schedule · no inference confidence.
    </Text>
    {status.limitations.map((line) => <Text key={line} variant="caption" tone="tertiary">{line}</Text>)}
  </View>;
}

function Input({ label, value, onChangeText, maxLength, capitalize }: {
  label: string; value: string; onChangeText: (value: string) => void; maxLength: number;
  capitalize?: 'none' | 'sentences' | 'words' | 'characters';
}) {
  const { c, feature } = useTheme();
  const { fontScale } = useWindowDimensions();
  const structured = maxLength === 5;
  const [focused, setFocused] = useState(false);
  return <View style={{ flex: 1, minWidth: structured ? structuredInputMinWidth(maxLength, fontScale) : space[10] * 2, gap: space[2] }}>
    <Text variant="calloutMedium">{label}</Text>
    <TextInput accessibilityLabel={label} value={value} onChangeText={onChangeText} maxLength={maxLength}
      onFocus={() => setFocused(true)} onBlur={() => setFocused(false)} autoComplete="off" importantForAutofill="no"
      autoCorrect={false} autoCapitalize={capitalize ?? 'none'} allowFontScaling maxFontSizeMultiplier={1.4}
      placeholder={label} placeholderTextColor={c.textSecondary}
      style={{ ...type[structured ? 'numeral' : 'body'], color: c.text, padding: space[4], minHeight: control.touchTarget,
        borderRadius: radius.md, borderWidth: control.hairline, borderColor: focused ? feature('volume').text : c.borderStrong,
        backgroundColor: c.surfaceRaised }} />
  </View>;
}

function DayChoice({ day, selected, onPress }: { day: string; selected: boolean; onPress: () => void }) {
  const { c, feature } = useTheme();
  const accent = feature('volume');
  return <PressableScale onPress={onPress} accessibilityLabel={day} accessibilityState={{ selected }}
    style={{ minWidth: control.touchTarget, minHeight: control.touchTarget, alignItems: 'center', justifyContent: 'center',
      paddingHorizontal: space[3], paddingVertical: space[2], borderRadius: radius.pill,
      borderWidth: control.hairline, borderColor: selected ? accent.text : c.borderStrong,
      backgroundColor: selected ? accent.soft : c.surfaceRaised }}>
    <Text variant="calloutMedium" color={selected ? accent.text : c.text}>{day}</Text>
  </PressableScale>;
}

function ValueStepper({ label, value, lo, hi, step, display, color, onChange }: {
  label: string; value: number; lo: number; hi: number; step: number; display: string; color: string;
  onChange: (value: number) => void;
}) {
  const { c } = useTheme();
  const move = (direction: number) => {
    const next = Math.round(Math.min(hi, Math.max(lo, value + direction * step)) * 100) / 100;
    if (next !== value) {
      haptic.tap();
      onChange(next);
    }
  };
  const button = { width: control.touchTarget, height: control.touchTarget, borderRadius: radius.pill,
    backgroundColor: c.surfaceRaised, borderWidth: control.hairline, borderColor: c.borderStrong,
    alignItems: 'center', justifyContent: 'center' } as const;
  return <View style={{ gap: space[4] }}>
    <Text variant="bodyMedium">{label}</Text>
    <View style={{ flexDirection: 'row', alignSelf: 'flex-end', alignItems: 'center', gap: space[4] }}>
      <PressableScale accessibilityLabel={`Decrease ${label}`} haptics={false} onPress={() => move(-1)} style={button}>
        <Minus size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />
      </PressableScale>
      <Text variant="title2" color={color} tabular style={{ minWidth: space[10], textAlign: 'center' }}
        accessibilityLiveRegion="polite">{display}</Text>
      <PressableScale accessibilityLabel={`Increase ${label}`} haptics={false} onPress={() => move(1)} style={button}>
        <Plus size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />
      </PressableScale>
    </View>
  </View>;
}
