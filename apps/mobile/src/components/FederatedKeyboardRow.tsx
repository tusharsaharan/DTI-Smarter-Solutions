import { useState } from 'react';
import { Alert } from 'react-native';
import { Row, Switch } from '@/ui';
import { setState, useAttune } from '@/state/store';
import { getAttuneNative } from '../../modules/attune-native';

export function FederatedKeyboardRow() {
  const kb = useAttune((s) => s.keyboard);
  const [saving, setSaving] = useState(false);

  const setJoined = async (joined: boolean) => {
    const native = getAttuneNative();
    if (!native || saving) return;
    setSaving(true);
    try {
      if (!await native.setFederatedKeyboardEnabled(joined)) {
        Alert.alert('Could not update federated learning');
        return;
      }
      setState((s) => (s.keyboard ? { keyboard: { ...s.keyboard, federated: { ...s.keyboard.federated, joined } } } : {}));
      if (joined) await native.syncFederatedKeyboard().catch(() => null);
    } catch {
      Alert.alert('Could not update federated learning');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Row title="Federated learning" subtitle="Share protected model updates."
      trailing={<Switch value={!!kb?.federated.joined} disabled={!kb || saving} onChange={setJoined}
        accessibilityLabel="Federated learning" />} />
  );
}
