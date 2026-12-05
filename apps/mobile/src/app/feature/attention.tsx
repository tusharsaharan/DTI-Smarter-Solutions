import { useState } from 'react';
import { View, type DimensionValue } from 'react-native';
import { control, radius, space, useTheme } from '@/theme';
import { Button, Card, PrivacyCard, Reveal, Screen, SectionHeader, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { GazeCalibration } from '@/components/GazeCalibration';
import { useAttune } from '@/state/store';
import { minutes } from '@/lib/format';
import { appDisplayName } from '@/lib/appDisplayName';
import { openPermissionSettings, permissionList } from '@/state/permissionInfo';

const camera = permissionList.find((p) => p.key === 'camera')!;

export default function AttentionScreen() {
  const { c } = useTheme();
  const day = useAttune((s) => s.attention[0] ?? null);
  const { enabled, missing } = useAttune((s) => s.features.attention);
  const live = useAttune((s) => s.attentionLive);
  const [panel, setPanel] = useState<'history' | 'settings' | null>(null);

  const grant = () => openPermissionSettings(permissionList.find((p) => missing.includes(p.key)) ?? camera);
  const maxHour = day ? Math.max(1, ...day.hourly) : 1;
  const barW = (min: number, total: number) => (Math.max(0, Math.min(100, (min / Math.max(total, 1)) * 100)) + '%') as DimensionValue;
  const source = live?.source === 'camera' ? 'Camera estimate'
    : live?.source === 'sensors' ? 'Motion estimate'
    : live?.source === 'usage' ? 'Android usage' : null;

  return (
    <Screen compact title="True Screen Time" back hero={<FeatureHero feature="attention" onGrant={grant} />} bottomInset={space[4]}>
      {enabled && (
        <Card style={{ gap: space[2] }}>
          <Text variant="title3">{live?.label ?? 'Waiting for a reading'}</Text>
          {source && <Text variant="callout" tone="secondary">{source}</Text>}
          {live?.source === 'sensors' && live.sensorSummary && (
            <Text variant="caption" tone="secondary">{live.sensorSummary}</Text>
          )}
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
          <GazeCalibration enabled={enabled} />
          <Button label="Camera access" variant="secondary" full onPress={() => openPermissionSettings(camera)} />
          <PrivacyCard
            senses="App usage, motion and optional camera gaze."
            stays="Daily totals and optional calibration."
            never="Camera frames or raw motion readings."
          />
        </>
      )}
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
