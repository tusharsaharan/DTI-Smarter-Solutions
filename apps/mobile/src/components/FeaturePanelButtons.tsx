import { View } from 'react-native';
import { space } from '@/theme';
import { Button } from '@/ui';

export type FeaturePanel = 'history' | 'settings' | null;

export function FeaturePanelButtons({ panel, onSelect }: {
  panel: FeaturePanel;
  onSelect: (panel: FeaturePanel) => void;
}) {
  return (
    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[3] }}>
      <View style={{ flex: 1, minWidth: space[10] * 3 }}>
        <Button full label={panel === 'history' ? 'Hide history' : 'History'} variant="secondary"
          onPress={() => onSelect(panel === 'history' ? null : 'history')} />
      </View>
      <View style={{ flex: 1, minWidth: space[10] * 3 }}>
        <Button full label={panel === 'settings' ? 'Hide settings' : 'Settings'} variant="secondary"
          onPress={() => onSelect(panel === 'settings' ? null : 'settings')} />
      </View>
    </View>
  );
}
