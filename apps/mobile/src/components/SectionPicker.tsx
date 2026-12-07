import { View } from 'react-native';
import { PressableScale, Text } from '@/ui';
import { control, radius, space, useTheme } from '@/theme';

export function SectionPicker<T extends string>({ options, value, onChange }: {
  options: readonly T[];
  value: T;
  onChange: (value: T) => void;
}) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
      {options.map((option) => {
        const selected = value === option;
        return (
          <PressableScale key={option} onPress={() => onChange(option)}
            accessibilityState={{ selected }}
            style={{ flexGrow: 1, paddingHorizontal: space[3], paddingVertical: space[2],
              minHeight: control.touchTarget, justifyContent: 'center', borderRadius: radius.md,
              backgroundColor: selected ? c.accent : c.surfaceRaised }}>
            <Text variant="calloutMedium" align="center" color={selected ? c.onAccent : c.text}>{option}</Text>
          </PressableScale>
        );
      })}
    </View>
  );
}
