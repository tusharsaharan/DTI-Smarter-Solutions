import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Alert, Linking, PermissionsAndroid, Platform, View } from 'react-native';
import { BellOff, BellRing, Calendar, MapPin, Moon, Pause, Smartphone, Undo2, Footprints, type LucideIcon } from 'lucide-react-native';
import { control, radius, space, useTheme } from '@/theme';
import { Button, Card, EmptyState, PressableScale, Reveal, Ring, Row, Screen, SectionHeader, Switch, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { FeatureMenu, FeatureMenuButton } from '@/components/FeatureMenu';
import { FeaturePanelButtons, type FeaturePanel } from '@/components/FeaturePanelButtons';
import { FocusLearning } from '@/components/FocusLearning';
import { useAttune } from '@/state/store';
import { refreshFocusState } from '@/state/focusActions';
import { focusCountdownSeconds, focusReason, freshFocusProbability } from '@/state/focusContract';
import { getAttuneNative } from '../../../modules/attune-native';
import type { NativeContextSignalEvidence } from '../../../modules/attune-native/contextEvidence';
import { clock } from '@/lib/format';
import { haptic } from '@/lib/haptics';
import type { FocusEvent, PermissionKey, PermissionStatus } from '@/state/types';

const EVENT: Record<FocusEvent['action'], { icon: LucideIcon; label: string }> = {
  dnd_on: { icon: Moon, label: 'Do Not Disturb on' },
  dnd_off: { icon: BellRing, label: 'Do Not Disturb off' },
  let_through: { icon: BellRing, label: 'Let through' },
  held: { icon: Pause, label: 'Held' },
};

const PERM_LABEL: Record<PermissionStatus, string> = { granted: 'Allowed', denied: 'Not allowed', unknown: 'Not asked' };

function signalStatus(signal: NativeContextSignalEvidence | undefined): string {
  if (signal?.status === 'stale') return 'Reading expired';
  if (signal?.status === 'read_failed') return 'Source unavailable';
  if (signal?.reason === 'activity_tracking_disabled') return 'Predictions are off';
  if (signal?.reason === 'focus_place_unset') return 'Campus not set';
  if (signal?.reason === 'focus_place_location_disabled') return 'Android location is off';
  return 'No current reading';
}

function grant() {
  const fallback = () => Linking.openSettings().catch(() => {});
  try {
    Linking.sendIntent('android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS').catch(fallback);
  } catch {
    fallback();
  }
}

export default function FocusScreen() {
  const { c, feature } = useTheme();
  const a = feature('focus');
  const dnd = useAttune((s) => s.dndActive);
  const ctx = useAttune((s) => s.context);
  const log = useAttune((s) => s.focusLog);
  const perms = useAttune((s) => s.permissions);
  const focus = useAttune((s) => s.focus);
  const nativeAvailable = !!getAttuneNative();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [placeBusy, setPlaceBusy] = useState(false);
  const [placeMessage, setPlaceMessage] = useState<string | null>(null);
  const [now, setNow] = useState(Date.now);
  const [panel, setPanel] = useState<FeaturePanel>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const [skipping, setSkipping] = useState(false);
  const skipRequest = useRef(false);
  const rules = { starred: focus?.allowPrioritySenders ?? true, repeat: focus?.allowRepeatCallers ?? true };
  const pending = focus?.pending ?? null;
  const countdownActive = pending !== null && panel !== 'settings';
  const countdown = focusCountdownSeconds(pending, now);
  const closeMenu = () => setMenuOpen(false);

  useEffect(() => {
    void refreshFocusState().then(() => setNow(Date.now())).catch(() => {});
  }, []);

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), countdownActive ? 1_000 : 5_000);
    return () => clearInterval(timer);
  }, [countdownActive]);

  useEffect(() => {
    if (!pending || !countdownActive) return;
    const timer = setTimeout(() => { void refreshFocusState().catch(() => {}); },
      Math.max(0, pending.deadlineAtMs - Date.now()) + 1_000);
    return () => clearTimeout(timer);
  }, [countdownActive, pending]);

  const skipPending = async () => {
    const native = getAttuneNative();
    if (!native || !pending || skipRequest.current) return;
    skipRequest.current = true;
    setSkipping(true);
    setError(null);
    try {
      const saved = await native.skipFocusPrediction(pending.id);
      await refreshFocusState();
      if (saved) haptic.toggle();
      else setError('Could not skip. Check the current Focus status.');
    } catch {
      setError('Could not confirm Skip. You can also skip in the Android notification.');
    } finally {
      skipRequest.current = false;
      setSkipping(false);
    }
  };

  const probability = freshFocusProbability(focus, now);
  const freshContext = ctx && now - ctx.at >= 0 && now - ctx.at <= 120_000 ? ctx : null;
  const score = probability !== null ? Math.round(100 * (1 - probability)) : freshContext ? Math.max(0, Math.min(100, freshContext.interruptibility)) : null;
  const sorted = [...log].sort((x, y) => y.at - x.at);
  const undoable = sorted.find((e) => e.action === 'dnd_on' || e.action === 'dnd_off');

  const manual = async (turnOn: boolean) => {
    if (busy) return;
    const native = getAttuneNative();
    if (!native) return;
    setBusy(true); setError(null);
    try {
      const result = await native.applyDnd(turnOn, rules.starred, rules.repeat);
      if (result.applied !== true) {
        setError(result.reason === 'not_active_no_snapshot'
          ? 'This DND state belongs to Android or another app. Change it in Android settings.'
          : typeof result.reason === 'string' ? focusReason(result.reason) : 'Android could not change DND. Check policy access and try again.');
      } else {
        haptic.toggle();
        if (result.feedbackSaved === false) setError('DND changed, but this choice could not be saved for learning.');
      }
      await refreshFocusState();
    } catch { setError('Could not change DND. Your Android state has not been replaced by a local toggle.'); }
    finally { setBusy(false); }
  };
  const undo = () => { if (undoable) void manual(undoable.action === 'dnd_off'); };

  const changeRule = async (key: keyof typeof rules, value: boolean) => {
    if (busy) return;
    const next = { ...rules, [key]: value };
    const native = getAttuneNative();
    if (!native) return;
    setBusy(true); setError(null);
    try {
      if (!await native.configureFocus(focus?.enabled ?? false, next.starred, next.repeat))
        setError('The exception rule could not be saved. Check DND access and retry.');
      await refreshFocusState();
    } catch { setError('Could not confirm this rule. Check the current Android DND policy before retrying.'); }
    finally { setBusy(false); }
  };

  const updatePlace = async (save: boolean) => {
    const native = getAttuneNative();
    if (!native || placeBusy) return;
    setPlaceBusy(true);
    setPlaceMessage(null);
    try {
      const fine = PermissionsAndroid.PERMISSIONS.ACCESS_FINE_LOCATION;
      if (save && !await PermissionsAndroid.check(fine)) {
        const coarse = PermissionsAndroid.PERMISSIONS.ACCESS_COARSE_LOCATION;
        const permissions = await PermissionsAndroid.requestMultiple([fine, coarse]);
        if (permissions[fine] !== PermissionsAndroid.RESULTS.GRANTED) {
          if (permissions[fine] === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) await Linking.openSettings();
          setPlaceMessage(focusReason(permissions[coarse] === PermissionsAndroid.RESULTS.GRANTED
            ? 'focus_place_precise_required' : 'focus_place_permission_required'));
          return;
        }
      }
      const result = save ? await native.saveFocusPlace() : await native.clearFocusPlace();
      setPlaceMessage(typeof result.reason === 'string' ? focusReason(result.reason) : 'Campus settings could not be changed.');
      await refreshFocusState();
    } catch { setPlaceMessage('Campus settings could not be changed.'); }
    finally { setPlaceBusy(false); }
  };

  const repairWarning = async () => {
    try {
      if (!await getAttuneNative()?.openSettings('focus_warning')) await Linking.openSettings();
    } catch { setError('Could not open Android notification settings.'); }
  };

  const allowSignal = async (key: PermissionKey) => {
    try {
      if (key === 'usageAccess') {
        if (!await getAttuneNative()?.openSettings('usage')) await Linking.openSettings();
        return;
      }
      const permission = key === 'calendar' ? PermissionsAndroid.PERMISSIONS.READ_CALENDAR
        : key === 'activityRecognition' && Number(Platform.Version) >= 29 ? PermissionsAndroid.PERMISSIONS.ACTIVITY_RECOGNITION
        : null;
      if (!permission || await PermissionsAndroid.request(permission) === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) {
        await Linking.openSettings();
      }
      await refreshFocusState();
    } catch { setError('Could not open Android permissions for this signal.'); }
  };

  const evidence = focus?.contextEvidence ?? freshContext?.evidence;
  const readings = evidence && now - evidence.capturedAtMs >= 0 && now - evidence.capturedAtMs <= evidence.freshnessWindowMs
    ? evidence.signals : {};
  const liveValue = (key: string) => {
    const signal = readings[key];
    return signal?.status === 'available' && signal.fresh ? signal.value : null;
  };
  const activity = liveValue('activity');
  const place = liveValue('placeDetection');
  const calendar = liveValue('calendarBusy');
  const foreground = liveValue('foregroundCategory');

  const signals: { icon: LucideIcon; label: string; value: string | null; reading: string; perm: PermissionKey }[] = [
    { icon: Footprints, label: 'Activity', value: typeof activity === 'string' ? (activity === 'vehicle' ? 'In a vehicle' : activity) : null, reading: 'activity', perm: 'activityRecognition' },
    { icon: Calendar, label: 'Calendar', value: typeof calendar === 'boolean' ? (calendar ? 'Busy' : 'Free') : null, reading: 'calendarBusy', perm: 'calendar' },
    { icon: MapPin, label: 'Place', value: place === 'college' ? (readings.placeDetection?.source.includes('wifi') ? 'On campus via Wi-Fi' : 'On campus') : place === 'outside' ? 'Away from campus' : null, reading: 'placeDetection', perm: 'location' },
    { icon: Smartphone, label: 'App in use', value: typeof foreground === 'string' ? foreground.replaceAll('_', ' ') : null, reading: 'foregroundCategory', perm: 'usageAccess' },
  ];

  return (
    <Screen compact back title="Smart Focus" hero={<FeatureHero feature="focus" onGrant={grant} />}
      action={<FeatureMenuButton label="Smart Focus options" open={menuOpen} onPress={() => setMenuOpen(true)} />}>
      <Reveal>
        <Card>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: space[5] }}>
            <Ring size={space[10] + space[9]} stroke={control.chart.ringStroke} progress={score === null ? 0 : score / 100} color={c.chart.primary}>
              <Text variant={score === null ? 'calloutMedium' : 'stat'} tabular accessibilityLabel={score === null ? 'Interruptibility unknown' : `Interruptibility ${score} of 100`}>
                {score === null ? 'Unknown' : Math.round(score)}
              </Text>
            </Ring>
            <View style={{ flex: 1, minWidth: space[10] * 2, gap: space[2] }}>
              <Text variant="overline" tone="tertiary" uppercase>
                Do Not Disturb
              </Text>
              <Text variant={nativeAvailable ? 'heroCompact' : 'title3'} color={dnd ? a.text : undefined}>
                {nativeAvailable ? (dnd ? 'On' : 'Off') : 'Unavailable'}
              </Text>
              <Text variant="caption" tone="secondary">
                {!nativeAvailable ? 'Android status unavailable' : score === null ? 'Waiting for context' : probability !== null ? 'Predicted interruptibility' : 'Context estimate'}
              </Text>
            </View>
          </View>
          <View style={{ marginTop: space[4], gap: space[3] }}>
            <Button label={focus?.ownsDnd ? 'End Attune DND' : 'Start DND now'} full loading={busy}
              disabled={!getAttuneNative() || busy || (dnd && !focus?.ownsDnd)} onPress={() => void manual(!focus?.ownsDnd)} />
             {dnd && !focus?.ownsDnd ? <Text variant="callout" tone="secondary">DND belongs to Android or another app. Attune will leave it alone.</Text> : null}
             {focus?.ownsDnd && focus.dndPhase !== 'active' ? <Text variant="callout" tone="secondary" accessibilityLiveRegion="polite">
               Android policy recovery is pending. End Attune DND to stop it, or check Android settings.
             </Text> : null}
             {focus?.policyUpdatePending ? <Text variant="callout" tone="danger" accessibilityLiveRegion="polite">
               {focus.policyUpdateReason ?? 'Your exception change has not been confirmed. Check the current Android DND policy.'}
             </Text> : null}
            {pending && panel !== 'settings' && (
              <>
                <Text variant="bodyMedium" tabular>
                  {!pending.confirmed ? 'Preparing DND warning' : countdown !== null && countdown > 0 ? `DND in ${countdown}s` : 'Checking DND status'}
                </Text>
                <Button label="Skip this time" variant="secondary" loading={skipping} onPress={() => void skipPending()} />
              </>
            )}
            {focus?.warningNeedsRepair && (
              <Button label="Fix warning notifications" variant="secondary" onPress={() => void repairWarning()} />
            )}
            {error ? <Text variant="callout" tone="danger" accessibilityLiveRegion="polite">{error}</Text> : null}
          </View>
        </Card>
      </Reveal>
      <FeaturePanelButtons panel={panel} onSelect={setPanel} />

      {panel === 'settings' && <>
        <FocusLearning />
        <SectionHeader title="Let through" />
        <Reveal index={1}>
          <Card>
            <RuleRow title="Starred contacts" sub="People starred in Android contacts" value={rules.starred} onChange={(v) => void changeRule('starred', v)} color={a.base} disabled={busy || !getAttuneNative()} />
            <RuleRow title="Repeat callers" sub="Android repeat-caller exception" value={rules.repeat} onChange={(v) => void changeRule('repeat', v)} color={a.base} disabled={busy || !getAttuneNative()} last />
            <Text variant="callout" tone="secondary" style={{ marginTop: space[3] }}>Priority Inbox alerts also depend on Android’s channel and DND settings; Focus cannot promise every alert will bypass them.</Text>
          </Card>
        </Reveal>

        <SectionHeader title="Context signals" />
        <Reveal index={2}>
          <Card>
            {freshContext?.reasons.map((reason) => (
              <Text key={reason} variant="callout" tone="secondary" style={{ marginBottom: space[2] }}>{reason}</Text>
            ))}
            {signals.map((s, i) => {
              const Icon = s.icon;
              const status = perms[s.perm];
              const canAllow = nativeAvailable && status !== 'granted' && s.perm !== 'location';
              return (
                <View
                  key={s.label}
                  accessible={!canAllow}
                  accessibilityLabel={`${s.label}: ${s.value ?? signalStatus(readings[s.reading])}. ${PERM_LABEL[status]}`}
                  style={{ flexDirection: 'row', alignItems: 'center', gap: space[4], paddingVertical: space[5], borderBottomWidth: i === signals.length - 1 ? 0 : 1, borderBottomColor: c.border }}
                >
                  <Icon size={control.icon} color={c.textSecondary} strokeWidth={control.stroke} />
                  <View style={{ flex: 1, minWidth: 0, gap: space[2] }}>
                    <Text variant="bodyMedium">{s.label}</Text>
                    {canAllow ? <PressableScale accessibilityRole="button" accessibilityLabel={`Allow ${s.label}`} hitSlop={control.hitSlop}
                      onPress={() => void allowSignal(s.perm)}><Text variant="caption" tone="secondary">Allow in Android</Text></PressableScale>
                      : <Text variant="caption" color={status === 'granted' ? c.success : c.textTertiary}>{PERM_LABEL[status]}</Text>}
                  </View>
                  <Text variant="calloutMedium" tone={s.value ? 'primary' : 'tertiary'} style={{ flex: 1, minWidth: 0, textAlign: 'right' }}>
                    {s.value ?? signalStatus(readings[s.reading])}
                  </Text>
                </View>
              );
            })}
            <View style={{ gap: space[3] }}>
              <Text variant="callout" tone="secondary">Save your campus while you’re there. The saved place stays on this phone.</Text>
              <Button label={focus?.placeConfigured ? 'Update saved campus' : 'Use current location as campus'} variant="secondary" disabled={!nativeAvailable || placeBusy} onPress={() => void updatePlace(true)} />
              {focus?.placeConfigured ? <Button label="Remove saved campus" variant="ghost" disabled={placeBusy} onPress={() => void updatePlace(false)} /> : null}
              {placeMessage ? <Text variant="callout" tone="secondary" accessibilityLiveRegion="polite">{placeMessage}</Text> : null}
            </View>
          </Card>
        </Reveal>
      </>}

      {panel === 'history' && <>
        <SectionHeader title="Focus history" action={undoable ? 'Undo last change' : undefined} onAction={undo} />
        <Reveal index={3}>
          <Card>
            {sorted.length === 0 ? (
              <EmptyState icon={<BellOff size={control.iconLarge} color={a.text} strokeWidth={control.stroke} />} title="No changes yet" body="Only sessions started by Attune can be undone." />
            ) : (
              <View>
                <View style={{ position: 'absolute', left: space[4], top: space[2], bottom: space[2], width: 1, backgroundColor: c.border }} />
                {sorted.slice(0, 12).map((e, i) => {
                  const meta = EVENT[e.action];
                  const Icon = meta.icon;
                  return (
                    <View key={e.id} accessible style={{ flexDirection: 'row', gap: space[4], paddingBottom: i === Math.min(sorted.length, 12) - 1 ? 0 : space[6] }}>
                      <View style={{ width: space[7], height: space[7], borderRadius: radius.pill, backgroundColor: e.action === 'dnd_on' ? a.soft : c.surfaceRaised, borderWidth: 1, borderColor: c.surface, alignItems: 'center', justifyContent: 'center' }}>
                        <Icon size={control.iconSmall} color={e.action === 'dnd_on' ? a.text : c.textSecondary} strokeWidth={control.stroke} />
                      </View>
                      <View style={{ flex: 1, minWidth: 0, gap: space[2] }}>
                        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2], justifyContent: 'space-between' }}>
                          <Text variant="calloutMedium" style={{ flexShrink: 1 }}>{meta.label}</Text>
                          <Text variant="numeral" tone="tertiary">
                            {clock(e.at)}
                          </Text>
                        </View>
                        <Text variant="callout" tone="secondary">
                          {focusReason(e.reason)}
                        </Text>
                      </View>
                    </View>
                  );
                })}
              </View>
            )}
            {undoable && (
              <PressableScale onPress={undo} haptics={false} accessibilityLabel="Undo last change" style={{ flexDirection: 'row', alignItems: 'center', gap: space[2], marginTop: space[6], alignSelf: 'flex-start', minHeight: control.touchTarget, paddingVertical: space[3], paddingHorizontal: space[4], borderRadius: radius.pill, backgroundColor: c.surfaceRaised }}>
                <Undo2 size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />
                <Text variant="calloutMedium">Undo last change</Text>
              </PressableScale>
            )}
          </Card>
        </Reveal>
      </>}

      <FeatureMenu label="Smart Focus options" open={menuOpen} onClose={closeMenu}>
        <Row title="Do Not Disturb access" onPress={() => { closeMenu(); grant(); }} />
        <Row title="Warning notifications" onPress={() => { closeMenu(); void repairWarning(); }} />
        <Row title="Timetable and learning" onPress={() => { closeMenu(); setPanel('settings'); }} />
        <Row title="Privacy" last onPress={() => {
          closeMenu();
          Alert.alert('Smart Focus privacy', 'Timetable and learning data are encrypted on this phone. Google’s OCR SDK may send performance metrics. Clear your Focus data in Settings.');
        }} />
      </FeatureMenu>
    </Screen>
  );
}

function RuleRow({ title, sub, value, onChange, color, last, disabled }: { title: string; sub: string; value: boolean; onChange: (v: boolean) => void; color: string; last?: boolean; disabled?: boolean }): ReactNode {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[4], paddingVertical: space[5], borderBottomWidth: last ? 0 : 1, borderBottomColor: c.border }}>
      <View style={{ flex: 1, minWidth: 0, gap: space[2] }}>
        <Text variant="bodyMedium">{title}</Text>
        <Text variant="callout" tone="secondary">
          {sub}
        </Text>
      </View>
      <Switch value={value} onChange={onChange} color={color} accessibilityLabel={title} disabled={disabled} />
    </View>
  );
}
