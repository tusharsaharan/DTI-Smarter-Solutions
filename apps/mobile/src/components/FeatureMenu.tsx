import type { ReactNode } from 'react';
import { Modal, Pressable, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Menu } from 'lucide-react-native';
import { control, layout, radius, space, useTheme } from '@/theme';
import { Card, PressableScale } from '@/ui';

export function FeatureMenuButton({ label, open, onPress }: {
  label: string;
  open: boolean;
  onPress: () => void;
}) {
  const { c } = useTheme();
  return (
    <PressableScale onPress={onPress} accessibilityLabel={label} accessibilityState={{ expanded: open }}
      style={{ width: control.touchTarget, height: control.touchTarget, alignItems: 'center',
        justifyContent: 'center', borderRadius: radius.pill, backgroundColor: c.surfaceRaised }}>
      <Menu size={control.icon} color={c.text} strokeWidth={control.stroke} />
    </PressableScale>
  );
}

export function FeatureMenu({ label, open, onClose, children }: {
  label: string;
  open: boolean;
  onClose: () => void;
  children: ReactNode;
}) {
  const { c } = useTheme();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  return (
    <Modal transparent visible={open} onRequestClose={onClose}>
      <View style={{ flex: 1 }}>
        <Pressable accessibilityLabel={`Close ${label}`} accessibilityRole="button" onPress={onClose}
          style={{ position: 'absolute', inset: 0 }} />
        <Card raised accessibilityViewIsModal style={{
          position: 'absolute',
          top: insets.top + layout.headerHeight + space[1],
          right: Math.max(layout.gutter, (width - layout.maxContent) / 2),
          width: Math.min(space[11] * 5, width - layout.gutter * 2 - insets.left - insets.right),
          paddingVertical: 0,
          borderColor: c.borderStrong,
          elevation: space[3],
        }}>
          {children}
        </Card>
      </View>
    </Modal>
  );
}
