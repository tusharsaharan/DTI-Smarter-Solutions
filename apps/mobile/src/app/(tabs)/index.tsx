import { useState } from 'react';
import { Redirect, router } from 'expo-router';
import { UserRound } from 'lucide-react-native';
import { control, radius, useTheme } from '@/theme';
import { PressableScale } from '@/ui';
import { useAttune } from '@/state/store';
import { Screen } from '@/ui/Screen';
import { Button } from '@/ui/Button';
import { ContextCard } from '@/components/ContextCard';
import { FeatureIndex } from '@/components/FeatureIndex';
import { TAB_BAR_SPACE } from '@/components/TabBar';

export default function Today() {
  const { c } = useTheme();
  const hydrated = useAttune((s) => s.hydrated);
  const onboarded = useAttune((s) => s.onboarded);
  const [showContext, setShowContext] = useState(false);

  if (hydrated && !onboarded) return <Redirect href="/onboarding" />;

  return (
    <Screen title="Attune" compact bottomInset={TAB_BAR_SPACE} action={
      <PressableScale accessibilityLabel="Open profile" onPress={() => router.navigate('./profile')}
        style={{ width: control.touchTarget, height: control.touchTarget, alignItems: 'center',
          justifyContent: 'center', borderRadius: radius.pill, backgroundColor: c.surfaceRaised }}>
        <UserRound size={control.icon} color={c.text} strokeWidth={control.stroke} />
      </PressableScale>
    }>
      <FeatureIndex />
      <Button full variant="secondary" label={showContext ? 'Hide context' : 'Phone context'}
        onPress={() => setShowContext((value) => !value)} />
      {showContext && <ContextCard />}
    </Screen>
  );
}
