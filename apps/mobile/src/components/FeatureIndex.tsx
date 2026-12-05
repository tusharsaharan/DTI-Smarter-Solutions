import { View } from 'react-native';
import { router } from 'expo-router';
import { Bell, ChevronRight, Eye, Keyboard, Moon, Volume2 } from 'lucide-react-native';
import { control, featureOrder, features, radius, space, useTheme, type FeatureKey } from '@/theme';
import { useAttune } from '@/state/store';
import { PressableScale, Text } from '@/ui';

const icons = { notify: Bell, keyboard: Keyboard, focus: Moon, attention: Eye, volume: Volume2 };

export function FeatureIndex() {
  return (
    <View style={{ gap: space[3] }}>
      {featureOrder.map((key) => <FeatureIndexRow key={key} featureKey={key} />)}
    </View>
  );
}

function FeatureIndexRow({ featureKey }: { featureKey: FeatureKey }) {
  const { c, feature } = useTheme();
  const status = useAttune((s) => s.features[featureKey]);
  const meta = features[featureKey];
  const Icon = icons[featureKey];
  const state = !status.enabled ? 'Off' : status.mode === 'full' ? 'On' : status.mode === 'off' ? 'Inactive' : 'Limited';

  return (
    <PressableScale onPress={() => router.push(`/feature/${featureKey}` as never)}
      accessibilityRole="button"
      accessibilityLabel={`${meta.name}, ${state}`}
      testID={`feature-index-${featureKey}`}
      style={{
        minHeight: control.touchTarget, flexDirection: 'row', alignItems: 'center', gap: space[4],
        backgroundColor: c.surface, borderRadius: radius.md, borderColor: c.border,
        borderWidth: control.hairline, paddingVertical: space[3], paddingHorizontal: space[4],
      }}>
      <Icon size={control.icon} color={feature(featureKey).text} strokeWidth={control.stroke} />
      <View style={{ flex: 1, minWidth: 0, gap: space[1] }}>
        <Text variant="bodyMedium">{meta.name}</Text>
        <Text variant="caption" tone="secondary">{state}</Text>
      </View>
      <ChevronRight size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />
    </PressableScale>
  );
}
