import { useState } from 'react';
import { Redirect } from 'expo-router';
import { useAttune } from '@/state/store';
import { Screen } from '@/ui/Screen';
import { Button } from '@/ui/Button';
import { ContextCard } from '@/components/ContextCard';
import { FeatureIndex } from '@/components/FeatureIndex';
import { TAB_BAR_SPACE } from '@/components/TabBar';

export default function Today() {
  const hydrated = useAttune((s) => s.hydrated);
  const onboarded = useAttune((s) => s.onboarded);
  const [showContext, setShowContext] = useState(false);

  if (hydrated && !onboarded) return <Redirect href="/onboarding" />;

  return (
    <Screen title="Attune" compact bottomInset={TAB_BAR_SPACE}>
      <FeatureIndex />
      <Button full variant="secondary" label={showContext ? 'Hide context' : 'Phone context'}
        onPress={() => setShowContext((value) => !value)} />
      {showContext && <ContextCard />}
    </Screen>
  );
}
