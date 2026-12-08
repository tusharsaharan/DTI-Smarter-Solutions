import { useCallback, useEffect, useState } from 'react';
import { useFocusEffect } from 'expo-router';
import { AppState, Modal, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { X } from 'lucide-react-native';
import { control, radius, space, useTheme } from '@/theme';
import { PressableScale, Text } from '@/ui';
import { getAttuneNative, type AmbientRingerProposal } from '../../modules/attune-native';

export function AmbientRingerCountdown() {
  const { c, feature } = useTheme();
  const accent = feature('volume');
  const insets = useSafeAreaInsets();
  const [proposal, setProposal] = useState<AmbientRingerProposal | null>(null);
  const [now, setNow] = useState(Date.now);

  useFocusEffect(useCallback(() => {
    const native = getAttuneNative();
    if (!native?.setAmbientCountdownAvailable) return;
    const subscription = native.addListener('onAmbientRingerCountdown', (event) => {
      if (AppState.currentState !== 'active') return;
      setNow(Date.now());
      setProposal(event.proposal);
    });
    const updateAvailability = (state: string | null | undefined) => {
      if (state !== 'active') setProposal(null);
      void native.setAmbientCountdownAvailable?.(state === 'active').catch(() => {});
    };
    const appState = AppState.addEventListener('change', updateAvailability);
    updateAvailability(AppState.currentState);
    return () => {
      appState.remove();
      subscription.remove();
      setProposal(null);
      void native.setAmbientCountdownAvailable?.(false).catch(() => {});
    };
  }, []));

  const deadline = proposal?.endsAtMs;
  useEffect(() => {
    if (!deadline) return;
    const tick = setInterval(() => setNow(Date.now()), 100);
    return () => clearInterval(tick);
  }, [deadline]);

  if (!proposal) return null;
  const cancel = () => {
    void getAttuneNative()?.cancelAmbientCountdown?.(proposal.id).catch(() => {});
  };
  const seconds = deadline ? Math.min(4, Math.max(0, Math.ceil((deadline - now) / 1_000))) : 4;
  const percent = (step: number) => Math.round(100 * step / Math.max(1, proposal.max));
  return (
    <Modal key={proposal.id} animationType="none" onRequestClose={cancel} statusBarTranslucent navigationBarTranslucent
      onShow={() => { void getAttuneNative()?.showAmbientCountdown?.(proposal.id).catch(() => {}); }}>
      <View accessibilityViewIsModal style={{ flex: 1, backgroundColor: c.bg, paddingTop: insets.top + space[4],
        paddingBottom: insets.bottom + space[4], paddingHorizontal: space[5] }}>
        <View style={{ flex: 1, justifyContent: 'center', alignItems: 'center', gap: space[4] }}>
          <Text variant="title1">{proposal.to > proposal.from ? 'Raising ringer' : 'Lowering ringer'}</Text>
          <Text variant="hero" color={accent.text} tabular>{seconds || 'Applying'}</Text>
          <Text variant="bodyMedium" tone="secondary">{percent(proposal.from)}% → {percent(proposal.to)}%</Text>
          <PressableScale onPress={cancel} accessibilityLabel="Cancel ringer change" accessibilityRole="button"
            style={{ minHeight: control.touchTarget, paddingHorizontal: space[6], flexDirection: 'row',
              gap: space[3], backgroundColor: c.surfaceRaised, borderRadius: radius.pill,
              borderWidth: control.hairline, borderColor: c.borderStrong, alignItems: 'center' }}>
            <X size={control.icon} color={c.text} strokeWidth={control.stroke} />
            <Text variant="bodyMedium">Cancel</Text>
          </PressableScale>
        </View>
      </View>
    </Modal>
  );
}
