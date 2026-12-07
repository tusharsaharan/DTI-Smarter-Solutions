import { router } from 'expo-router';
import { View } from 'react-native';
import { UserRound, Settings, ChartNoAxesColumn, ChevronRight } from 'lucide-react-native';
import { control, featureOrder, radius, space, useTheme } from '@/theme';
import { Card, Chip, Row, Screen, SectionHeader, Text } from '@/ui';
import { TAB_BAR_SPACE } from '@/components/TabBar';
import { useAttune } from '@/state/store';

const team = ['Aman', 'Prince', 'Riya', 'Shreya', 'Rahul', 'Yash', 'Tushar', 'Rakesh', 'Omprakash', 'Varshith'];

export default function Profile() {
  const { c } = useTheme();
  const active = useAttune((s) => featureOrder.filter((key) => s.features[key].enabled).length);
  const arrow = <ChevronRight size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />;
  return (
    <Screen title="Profile" compact bottomInset={TAB_BAR_SPACE}>
      <Card raised style={{ flexDirection: 'row', gap: space[4], alignItems: 'center' }}>
        <View style={{ padding: space[4], borderRadius: radius.pill, backgroundColor: c.surfacePressed }}>
          <UserRound size={control.iconLarge} color={c.text} strokeWidth={control.stroke} />
        </View>
        <View style={{ flex: 1, minWidth: 0, gap: space[1] }}>
          <Text variant="title3">This device</Text>
          <Text variant="callout" tone="secondary">{active} of {featureOrder.length} features enabled</Text>
        </View>
      </Card>
      <Card style={{ paddingVertical: 0 }}>
        <Row title="Activity" icon={<ChartNoAxesColumn size={control.icon} color={c.text} />} trailing={arrow} onPress={() => router.navigate('/week')} />
        <Row title="Settings" icon={<Settings size={control.icon} color={c.text} />} trailing={arrow} onPress={() => router.navigate('/you')} last />
      </Card>
      <SectionHeader title="About Attune" />
      <Card style={{ gap: space[3] }}>
        <Text variant="callout" tone="secondary">Design Thinking and Innovation project</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
          {team.map((name) => <Chip key={name} label={name} />)}
        </View>
      </Card>
    </Screen>
  );
}
