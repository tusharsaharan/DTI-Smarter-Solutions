import { useState } from 'react';
import { Modal, Pressable, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { router } from 'expo-router';
import { Bell, Check, ChevronRight, Eye, Keyboard, Menu, Moon, Volume2 } from 'lucide-react-native';
import { control, layout, radius, space, useTheme } from '@/theme';
import { useAttune } from '@/state/store';
import { minutes } from '@/lib/format';
import { Card, PressableScale, Row, Screen, Text } from '@/ui';
import { SectionPicker } from '@/components/SectionPicker';
import { TAB_BAR_SPACE } from '@/components/TabBar';
import type { FocusEvent, VolumeSample } from '@/state/types';
import { numeralVariant, numeralWidth } from '@/ui/numeralVariant';
import { summarizeAttention } from '@/state/attentionContract';

/** Minutes the phone spent in Do Not Disturb, from the on/off log. */
function dndMinutes(log: FocusEvent[], active: boolean, now: number): number {
  const edges = log.filter((e) => e.action === 'dnd_on' || e.action === 'dnd_off').sort((a, b) => a.at - b.at);
  let total = 0;
  let onAt: number | null = null;
  for (const e of edges) {
    if (e.action === 'dnd_on') onAt ??= e.at;
    else if (onAt !== null) {
      total += e.at - onAt;
      onAt = null;
    }
  }
  if (onAt !== null && active) total += now - onAt;
  return total / 60000;
}

function volumeChanges(v: VolumeSample[]): number {
  let n = 0;
  for (let i = 1; i < v.length; i++) if (Math.abs(v[i].ringVolume - v[i - 1].ringVolume) >= 0.05) n++;
  return n;
}

function Stat({ value, label, color }: { value: string; label: string; color?: string }) {
  const { width, fontScale } = useWindowDimensions();
  const available = Math.min(width, layout.maxContent + layout.gutter * 2) - layout.gutter * 2;
  const minWidth = Math.min(available, Math.max(space[10] * 2, numeralWidth(value, fontScale)));
  const [measured, setMeasured] = useState(0);
  return (
    <View onLayout={(event) => setMeasured(event.nativeEvent.layout.width)} style={{ flex: 1, minWidth, gap: space[3] }}>
      <Text variant={numeralVariant(value, measured || minWidth, fontScale, 'stat')} color={color} tabular>
        {value}
      </Text>
      <Text variant="callout" tone="secondary">
        {label}
      </Text>
    </View>
  );
}

const sections = ['Screen time', 'Inbox', 'Focus', 'More'] as const;
const periods = ['Today', 'Last 7 days'] as const;

function ActivityMenu({ section, onSelect }: {
  section: (typeof sections)[number];
  onSelect: (value: (typeof sections)[number]) => void;
}) {
  const { c } = useTheme();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const [open, setOpen] = useState(false);
  const close = () => setOpen(false);
  return (
    <>
      <PressableScale onPress={() => setOpen(true)} accessibilityLabel="Activity sections"
        accessibilityHint={`Current section: ${section}`} accessibilityState={{ expanded: open }}
        style={{ width: control.touchTarget, height: control.touchTarget, alignItems: 'center',
          justifyContent: 'center', borderRadius: radius.pill, backgroundColor: c.surfaceRaised }}>
        <Menu size={control.icon} color={c.text} strokeWidth={control.stroke} />
      </PressableScale>
      <Modal transparent visible={open} onRequestClose={close}>
        <View style={{ flex: 1 }}>
          <Pressable accessibilityLabel="Close activity menu" accessibilityRole="button" onPress={close}
            style={{ position: 'absolute', inset: 0 }} />
          <Card raised accessibilityViewIsModal style={{ position: 'absolute', elevation: space[3],
            top: insets.top + layout.headerHeight + space[1],
            right: Math.max(layout.gutter, (width - layout.maxContent) / 2) + insets.right,
            width: Math.min(space[11] * 4, width - layout.gutter * 2 - insets.left - insets.right),
            paddingVertical: 0, borderColor: c.borderStrong }}>
            {sections.map((item, index) => (
              <Row key={item} title={item} last={index === sections.length - 1}
                trailing={item === section ? <Check size={control.iconSmall} color={c.text} strokeWidth={control.stroke} /> : undefined}
                onPress={() => { onSelect(item); close(); }} />
            ))}
          </Card>
        </View>
      </Modal>
    </>
  );
}

function dateKey(date: Date) {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

export default function Activity() {
  const { c, feature } = useTheme();
  const attention = useAttune((s) => s.attention);
  const notifications = useAttune((s) => s.notifications);
  const focusLog = useAttune((s) => s.focusLog);
  const dndActive = useAttune((s) => s.dndActive);
  const volume = useAttune((s) => s.volume);
  const keyboard = useAttune((s) => s.keyboard);
  const [section, setSection] = useState<(typeof sections)[number]>('Screen time');
  const [period, setPeriod] = useState<(typeof periods)[number]>('Today');

  const now = new Date();
  const start = new Date(now.getFullYear(), now.getMonth(), now.getDate() - (period === 'Today' ? 0 : 6));
  const from = dateKey(start);
  const through = dateKey(now);
  const days = attention.filter((day) => day.date >= from && day.date <= through);
  const summary = summarizeAttention(days);
  const hasEstimate = summary.classifiedMin > 0 || days.some((day) => day.source !== 'usage' && day.attendedMin > 0);
  const chartMax = Math.max(1, ...summary.hourly);
  const priority = notifications.filter((n) => n.verdict === 'priority').length;
  const held = notifications.filter((n) => n.verdict === 'digest').length;
  const calls = focusLog.filter((event) => event.action === 'let_through').length;
  const dnd = dndMinutes(focusLog, dndActive, now.getTime());
  const arrow = <ChevronRight size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />;

  return (
    <Screen title="Activity" compact bottomInset={TAB_BAR_SPACE}
      action={<ActivityMenu section={section} onSelect={setSection} />}>
      {section === 'Screen time' && (
        <>
          <SectionPicker options={periods} value={period} onChange={setPeriod} />
          <Card raised style={{ gap: space[4] }}>
            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[4] }}>
              <Stat value={summary.days ? minutes(summary.screenOnMin) : '—'} label="Screen time" color={feature('attention').text} />
              <Stat value={hasEstimate ? minutes(summary.attendedMin) : '—'} label="Estimated attention" />
            </View>
            <Text variant="caption" tone="secondary">
              {summary.days === 0 ? 'No screen time recorded' : !hasEstimate ? 'Android usage only' :
                `${minutes(summary.unknownMin)} unclassified`}
            </Text>
          </Card>
          <Card style={{ gap: space[4] }}>
            <Text variant="title3">{period === 'Today' ? 'By hour' : 'By hour across 7 days'}</Text>
            {summary.hourly.some((value) => value > 0) ? (
              <View accessible accessibilityLabel="Recorded activity by hour" style={{ gap: space[3] }}>
                <View style={{ flexDirection: 'row', alignItems: 'flex-end', height: control.chart.hourly.height, gap: control.chart.hourly.gap }}>
                  {summary.hourly.map((value, hour) => (
                    <View key={hour} style={{ flex: 1, borderRadius: radius.xs,
                      height: Math.max(control.chart.hourly.emptyHeight, value / chartMax * control.chart.hourly.height),
                      backgroundColor: value > 0 ? c.chart.primary : c.surfacePressed }} />
                  ))}
                </View>
                <View style={{ flexDirection: 'row', justifyContent: 'space-between' }}>
                  {['12 am', '6 am', '12 pm', '6 pm'].map((label) => <Text key={label} variant="caption" tone="secondary">{label}</Text>)}
                </View>
              </View>
            ) : <Text variant="callout" tone="secondary">No hourly data</Text>}
          </Card>
          <Card style={{ paddingVertical: 0 }}>
            <Row title="Open True Screen Time" icon={<Eye size={control.icon} color={c.text} />} trailing={arrow}
              onPress={() => router.push('/feature/attention')} last />
          </Card>
        </>
      )}
      {section === 'Inbox' && (
        <>
          <Card raised style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[4] }}>
            <Stat value={String(priority)} label="Priority" />
            <Stat value={String(held)} label="Held for later" />
          </Card>
          <Card style={{ paddingVertical: 0 }}>
            <Row title="Open Priority Inbox" icon={<Bell size={control.icon} color={c.text} />} trailing={arrow}
              onPress={() => router.push('/feature/notify')} last />
          </Card>
        </>
      )}
      {section === 'Focus' && (
        <>
          <Card raised style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[4] }}>
            <Stat value={minutes(dnd)} label="Logged in Do Not Disturb" />
            <Stat value={String(calls)} label="Calls let through" />
          </Card>
          <Card style={{ paddingVertical: 0 }}>
            <Row title="Open Smart Focus" icon={<Moon size={control.icon} color={c.text} />} trailing={arrow}
              onPress={() => router.push('/feature/focus')} last />
          </Card>
        </>
      )}
      {section === 'More' && (
        <Card style={{ paddingVertical: 0 }}>
          <Row title="Attune Keyboard" subtitle={keyboard ? `${keyboard.correctionsAvoided} corrections avoided · ${keyboard.keystrokesSaved} keys saved` : 'No typing stats'}
            icon={<Keyboard size={control.icon} color={c.text} />} trailing={arrow} onPress={() => router.push('/feature/keyboard')} />
          <Row title="Ambient Volume" subtitle={volume.length > 1 ? `${volumeChanges(volume)} recorded changes` : 'No volume changes'}
            icon={<Volume2 size={control.icon} color={c.text} />} trailing={arrow} onPress={() => router.push('/feature/volume')} last />
        </Card>
      )}
    </Screen>
  );
}
