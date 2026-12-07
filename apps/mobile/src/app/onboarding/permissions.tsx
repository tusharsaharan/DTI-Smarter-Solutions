import { useCallback, useState } from 'react';
import { ScrollView, View } from 'react-native';
import Animated, { FadeIn, FadeOut } from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { router } from 'expo-router';
import { ChevronLeft } from 'lucide-react-native';
import { control, layout, motion, radius, space, useTheme } from '@/theme';
import { Button, Card, FeatureIcon, PressableScale, Text } from '@/ui';
import { haptic } from '@/lib/haptics';
import { completeOnboarding } from '@/state/persist';
import { openPermissionSettings, permissionList } from '@/state/permissionInfo';
import { useMotionPreference } from '@/ui/useMotionPreference';
import { useScreenBack } from '@/ui/useScreenBack';

const FEATURE_NAMES = { notify: 'Inbox', keyboard: 'Keyboard', focus: 'Focus', attention: 'Screen time', volume: 'Volume' } as const;

export default function Permissions() {
  const { c } = useTheme();
  const reduced = useMotionPreference();
  const insets = useSafeAreaInsets();
  const [i, setI] = useState(0);
  const goBack = useScreenBack('/onboarding', useCallback(() => {
    if (i === 0) return false;
    setI((step) => Math.max(0, step - 1));
    return true;
  }, [i]));
  const total = permissionList.length;
  const p = permissionList[Math.min(i, total - 1)];
  const done = i >= total;

  const finish = () => {
    haptic.success();
    completeOnboarding();
    router.dismissTo('/');
  };
  const next = () => setI((n) => n + 1);

  return (
    <View style={{ flex: 1, backgroundColor: c.bg, paddingTop: insets.top + space[3], paddingBottom: insets.bottom + space[5] }}>
      <View style={{ width: '100%', maxWidth: layout.maxContent + layout.gutter * 2, alignSelf: 'center', paddingHorizontal: layout.gutter, flexDirection: 'row', alignItems: 'center', gap: space[4] }}>
        <PressableScale
          accessibilityLabel="Back"
          onPress={goBack}
          style={{ width: control.touchTarget, height: control.touchTarget, borderRadius: radius.pill, alignItems: 'center', justifyContent: 'center', backgroundColor: c.surface }}
        >
          <ChevronLeft size={control.iconLarge} color={c.text} strokeWidth={control.stroke} />
        </PressableScale>
        <View
          style={{ flex: 1, flexDirection: 'row', gap: space[1] }}
          accessible
          accessibilityLabel={`Step ${Math.min(i + 1, total)} of ${total}`}
        >
          {permissionList.map((q, n) => (
            <Segment key={q.key} filled={n < i || done} current={n === i && !done} />
          ))}
        </View>
      </View>

      <ScrollView
        style={{ flex: 1 }}
        showsVerticalScrollIndicator={false}
        contentContainerStyle={{ flexGrow: 1, width: '100%', maxWidth: layout.maxContent + layout.gutter * 2, alignSelf: 'center', paddingHorizontal: layout.gutter, paddingVertical: space[7], justifyContent: 'center' }}
      >
        {done ? (
          <Animated.View entering={reduced ? undefined : FadeIn.duration(motion.duration.base)} style={{ gap: space[6] }}>
            <Text variant="overline" tone="tertiary" uppercase>
              All set
            </Text>
            <Text variant="heroCompact" accessibilityRole="header">
              You can change any of this later.
            </Text>
            <Text variant="body" tone="secondary">
              Anything skipped stays off, and each feature quietly does what it can without it. You will find every permission under You.
            </Text>
          </Animated.View>
        ) : (
          <Animated.View
            key={p.key}
            entering={reduced ? undefined : FadeIn.duration(motion.duration.base)}
            exiting={reduced ? undefined : FadeOut.duration(motion.duration.fast)}
            style={{ gap: space[6] }}
          >
            <Text variant="overline" tone="tertiary" uppercase>
              {i + 1} of {total}
              {p.optional ? ' · optional' : ''}
            </Text>
            <Text variant="heroCompact" accessibilityRole="header">
              {p.title}
            </Text>
            <Text variant="body" tone="secondary">
              {p.why}
            </Text>
            <Card raised>
              <Text variant="overline" tone="tertiary" uppercase style={{ marginBottom: space[3] }}>
                Powers
              </Text>
              <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[3] }}>
                {p.powers.map((k) => (
                  <View key={k} style={{ flexDirection: 'row', alignItems: 'center', gap: space[2] }}>
                    <FeatureIcon feature={k} size={space[7]} />
                    <Text variant="calloutMedium">{FEATURE_NAMES[k]}</Text>
                  </View>
                ))}
              </View>
            </Card>
          </Animated.View>
        )}
      </ScrollView>

      <View style={{ width: '100%', maxWidth: layout.maxContent + layout.gutter * 2, alignSelf: 'center', paddingHorizontal: layout.gutter, gap: space[3] }}>
        {done ? (
          <Button label="Finish" onPress={finish} full />
        ) : (
          <>
            <Button
              label="Allow"
              full
              onPress={async () => {
                await openPermissionSettings(p);
                next();
              }}
            />
            <Button label="Not now" variant="ghost" full onPress={next} />
          </>
        )}
      </View>
    </View>
  );
}

function Segment({ filled, current }: { filled: boolean; current: boolean }) {
  const { c } = useTheme();
  return (
    <View
      style={{ flex: 1, height: space[1], borderRadius: radius.pill, backgroundColor: filled || current ? c.text : c.surfacePressed, opacity: current ? 1 : filled ? 0.7 : 1 }}
    />
  );
}
