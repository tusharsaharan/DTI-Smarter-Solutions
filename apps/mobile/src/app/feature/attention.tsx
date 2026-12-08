import { useState } from 'react';
import { Alert, View, type DimensionValue } from 'react-native';
import { router } from 'expo-router';
import { control, radius, space, useTheme } from '@/theme';
import { Button, Card, Reveal, Row, Screen, SectionHeader, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { FeatureMenu, FeatureMenuButton } from '@/components/FeatureMenu';
import { useAttune } from '@/state/store';
import { attentionDisplayLabel, motionDisplayLabel } from '@/state/attentionContract';
import { minutes } from '@/lib/format';
import { appDisplayName } from '@/lib/appDisplayName';
import { openPermissionSettings, permissionList } from '@/state/permissionInfo';

const camera = permissionList.find((p) => p.key === 'camera')!;
const usage = permissionList.find((p) => p.key === 'usageAccess')!;

export default function AttentionScreen() {
  const { c } = useTheme();
  const day = useAttune((s) => s.attention[0] ?? null);
  const { enabled, missing } = useAttune((s) => s.features.attention);
  const live = useAttune((s) => s.attentionLive);
  const [panel, setPanel] = useState<'history' | 'settings' | null>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const closeMenu = () => setMenuOpen(false);
  const openCalibration = () => {
    closeMenu();
    router.push('/feature/gaze-calibration');
  };

  const grant = () => openPermissionSettings(permissionList.find((p) => missing.includes(p.key)) ?? camera);
  const maxHour = day ? Math.max(1, ...day.hourly) : 1;
  const motionLabel = motionDisplayLabel(live);
  const barW = (min: number, total: number) => (Math.max(0, Math.min(100, (min / Math.max(total, 1)) * 100)) + '%') as DimensionValue;
  return (
    <Screen compact fixed={panel === null} title="True Screen Time" back hero={<FeatureHero feature="attention" onGrant={grant} />} bottomInset={space[4]}
      action={<FeatureMenuButton label="Screen Time options" open={menuOpen} onPress={() => setMenuOpen(true)} />}>
      {enabled && (
        <Card style={{ gap: space[4] }}>
          <View style={{ gap: space[1] }}>
            <Text variant="caption" tone="secondary">Camera estimate</Text>
            <Text variant="bodyMedium">{live ? attentionDisplayLabel(live) : 'Waiting for a reading'}</Text>
          </View>
          <View style={{ gap: space[1] }}>
            <Text variant="caption" tone="secondary">Motion estimate</Text>
            <Text variant="bodyMedium">{motionLabel}</Text>
            {live?.phonePosition && live.phonePosition !== 'Position unavailable' &&
              live.motionEstimate?.label === motionLabel && (
              <Text variant="caption" tone="secondary">{live.phonePosition}</Text>
            )}
          </View>
        </Card>
      )}

      <Card style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[5] }}>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Text variant="caption" tone="secondary">Screen time today</Text>
          <Text variant="title2" tabular>{day ? minutes(day.screenOnMin) : 'Unavailable'}</Text>
        </View>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Text variant="caption" tone="secondary">Attention estimate</Text>
          <Text variant="title2" tabular>{day && day.source !== 'usage' ? minutes(day.attendedMin) : 'Unavailable'}</Text>
        </View>
      </Card>

      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[3] }}>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Button full label={panel === 'history' ? 'Hide history' : 'History'} variant="secondary"
            onPress={() => setPanel(panel === 'history' ? null : 'history')} />
        </View>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Button full label={panel === 'settings' ? 'Hide settings' : 'Settings'} variant="secondary"
            onPress={() => setPanel(panel === 'settings' ? null : 'settings')} />
        </View>
      </View>

      {panel === 'history' && (<>
        <SectionHeader title="Hourly activity" />
        <Reveal index={2}>
          <Card>
            {day && day.hourly.some((v) => v > 0) ? (
              <View accessible accessibilityLabel="Attended minutes per hour across the day">
                <View style={{ flexDirection: 'row', alignItems: 'flex-end', height: control.chart.hourly.compactHeight, gap: control.chart.hourly.gap }}>
                  {day.hourly.map((v, h) => (
                    <View key={h} style={{ flex: 1, height: '100%', justifyContent: 'flex-end' }}>
                      <View
                        style={{
                          height: v > 0 ? Math.max(control.chart.hourly.minHeight, (v / maxHour) * control.chart.hourly.compactHeight) : control.chart.hourly.emptyHeight,
                          borderRadius: control.chart.hourly.radius,
                          backgroundColor: v > 0 ? c.chart.primary : c.surfacePressed,
                        }}
                      />
                    </View>
                  ))}
                </View>
                <View style={{ flexDirection: 'row', justifyContent: 'space-between', marginTop: space[2] }}>
                  {['12a', '6a', '12p', '6p', '11p'].map((t) => (
                    <Text key={t} variant="caption" tone="tertiary">
                      {t}
                    </Text>
                  ))}
                </View>
              </View>
            ) : (
              <Text variant="callout" tone="secondary">No hourly activity yet</Text>
            )}
          </Card>
        </Reveal>

        <SectionHeader title="By app" />
        <Reveal index={3}>
          <Card>
            {day && day.apps.length > 0 ? (
              <View style={{ gap: space[5] }}>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[4] }}>
                  <Legend color={c.chart.primary} label="Attended" />
                  <Legend color={c.chart.secondary} label="Glance" />
                  <Legend color={c.chart.tertiary} label="Passive" />
                </View>
                {day.apps.map((a) => (
                  <View
                    key={a.appPackage}
                    style={{ gap: space[2] }}
                    accessible
                    accessibilityLabel={`${appDisplayName(a.app)}: ${minutes(a.attendedMin)} attended, ${minutes(a.glanceMin)} glance, ${minutes(a.passiveMin)} passive`}
                  >
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2], justifyContent: 'space-between', alignItems: 'baseline' }}>
                      <Text variant="bodyMedium" style={{ flex: 1, minWidth: space[10] * 2 }}>{appDisplayName(a.app)}</Text>
                      <Text variant="numeral" tone="secondary">
                        {minutes(a.attendedMin)} / {minutes(a.screenOnMin)}
                      </Text>
                    </View>
                    <View style={{ height: control.chart.stackHeight, flexDirection: 'row', borderRadius: radius.pill, overflow: 'hidden', backgroundColor: c.surfaceRaised }}>
                      <View style={{ width: barW(a.attendedMin, a.screenOnMin), backgroundColor: c.chart.primary, borderRightWidth: control.hairline, borderRightColor: c.surfaceRaised }} />
                      <View style={{ width: barW(a.glanceMin, a.screenOnMin), backgroundColor: c.chart.secondary, borderRightWidth: control.hairline, borderRightColor: c.surfaceRaised }} />
                      <View style={{ width: barW(a.passiveMin, a.screenOnMin), backgroundColor: c.chart.tertiary }} />
                    </View>
                  </View>
                ))}
              </View>
            ) : (
              <Text variant="callout" tone="secondary">No app activity yet</Text>
            )}
          </Card>
        </Reveal>

      </>)}

      {panel === 'settings' && (
        <>
          {live?.cameraHint && <Text variant="callout" tone="secondary">{live.cameraHint}</Text>}
          <Button label="Gaze calibration" variant="secondary" full onPress={openCalibration} />
        </>
      )}
      <FeatureMenu label="Screen Time options" open={menuOpen} onClose={closeMenu}>
        <Row title="Gaze calibration" onPress={openCalibration} />
        <Row title="Camera access" onPress={() => { closeMenu(); openPermissionSettings(camera); }} />
        <Row title="Usage access" onPress={() => { closeMenu(); openPermissionSettings(usage); }} />
        <Row title="Privacy" last onPress={() => {
          closeMenu();
          Alert.alert('Screen Time privacy', 'Daily totals and calibration stay on this phone. Camera frames and raw sensor readings are discarded.');
        }} />
      </FeatureMenu>
    </Screen>
  );
}

function Legend({ color, label }: { color: string; label: string }) {
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[2] }}>
      <View style={{ width: space[2], height: space[2], borderRadius: radius.pill, backgroundColor: color }} />
      <Text variant="caption" tone="secondary">
        {label}
      </Text>
    </View>
  );
}
