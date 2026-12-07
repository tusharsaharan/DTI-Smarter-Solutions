import { useState } from 'react';
import { Alert, Linking, View } from 'react-native';
import { ChevronRight, ShieldCheck, Trash2 } from 'lucide-react-native';
import { control, featureOrder, features, space, useTheme } from '@/theme';
import { Card, FeatureIcon, Row, Screen, Switch, Text } from '@/ui';
import { SectionPicker } from '@/components/SectionPicker';
import { TAB_BAR_SPACE } from '@/components/TabBar';
import { useAttune } from '@/state/store';
import { toggleFeature } from '@/state/nativeActions';
import { openPermissionSettings, permissionList } from '@/state/permissionInfo';
import { clearDesignPreview, loadDesignPreview } from '@/state/preview';
import { wipeAll } from '@/state/persist';
import { refreshFocusState } from '@/state/focusActions';
import { haptic } from '@/lib/haptics';
import type { PermissionStatus } from '@/state/types';

const STATUS: Record<PermissionStatus, string> = { granted: 'Granted', denied: 'Denied', unknown: 'Not checked' };

const sections = ['Features', 'Permissions', 'Privacy'] as const;

export default function Settings() {
  const { c } = useTheme();
  const permissions = useAttune((s) => s.permissions);
  const enabled = useAttune((s) => s.features);
  const [section, setSection] = useState<(typeof sections)[number]>('Features');
  const [preview, setPreview] = useState(false);
  const [deleting, setDeleting] = useState(false);

  const confirmWipe = () => {
    if (deleting) return;
    haptic.warn();
    Alert.alert('Delete all data?', 'This clears your stored data and resets settings. Automatic Focus stops; manual DND stays unchanged. It cannot be undone.', [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Delete', style: 'destructive', onPress: () => {
        setDeleting(true);
        void wipeAll().catch(async (error: unknown) => {
          await refreshFocusState().catch(() => {});
          Alert.alert('Deletion not complete', error instanceof Error ? error.message : 'Some data could not be cleared. Reopen Attune and try again.');
        }).finally(() => setDeleting(false));
      } },
    ]);
  };

  const dot = (s: PermissionStatus) => (s === 'granted' ? c.success : s === 'denied' ? c.danger : c.textTertiary);

  return (
    <Screen title="Settings" compact bottomInset={TAB_BAR_SPACE}>
      <SectionPicker options={sections} value={section} onChange={setSection} />
      {section === 'Features' && (
        <Card style={{ paddingVertical: 0 }}>
          {featureOrder.map((key, index) => (
            <Row key={key} last={index === featureOrder.length - 1}
              icon={<FeatureIcon feature={key} size={control.feature.icon} />}
              title={features[key].name}
              trailing={<Switch value={enabled[key].enabled} onChange={(value) => void toggleFeature(key, value)}
                color={c.feature[key].base} accessibilityLabel={features[key].name} />} />
          ))}
        </Card>
      )}
      {section === 'Permissions' && (
        <>
          <Card style={{ paddingVertical: 0 }}>
            {permissionList.map((permission, index) => {
              const status = permissions[permission.key];
              return (
                <Row key={permission.key} last={index === permissionList.length - 1}
                  title={permission.title} subtitle={`${permission.optional ? 'Optional · ' : ''}${STATUS[status]}`}
                  onPress={() => openPermissionSettings(permission)}
                  trailing={
                    <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[2] }}>
                      <View style={{ width: control.dot, height: control.dot, borderRadius: control.dot, backgroundColor: dot(status) }} />
                      <ChevronRight size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />
                    </View>
                  } />
              );
            })}
          </Card>
          <Card style={{ paddingVertical: 0 }}>
            <Row title="Android app settings" onPress={() => void Linking.openSettings().catch(() =>
              Alert.alert('Android settings unavailable'))}
              trailing={<ChevronRight size={control.iconSmall} color={c.textSecondary} />} last />
          </Card>
        </>
      )}
      {section === 'Privacy' && (
        <>
          <Card style={{ gap: space[3] }}>
            <ShieldCheck size={control.icon} color={c.success} strokeWidth={control.stroke} />
            <Text variant="title3">On-device processing</Text>
            <Text variant="callout" tone="secondary">Messages, typing, audio and camera frames stay on this phone. Keyboard model updates are opt-in.</Text>
          </Card>
          <Card style={{ paddingVertical: 0 }}>
            <Row title={deleting ? 'Deleting data…' : 'Delete all data'} onPress={deleting ? undefined : confirmWipe}
              icon={<Trash2 size={control.iconSmall} color={c.danger} strokeWidth={control.stroke} />} last />
          </Card>
        </>
      )}
      {__DEV__ && section === 'Privacy' && (
        <Card>
          <Row
            last
            title="Design preview"
            subtitle="Fill screens with sample data. Dev builds only."
            trailing={
              <Switch
                value={preview}
                onChange={(v) => {
                  setPreview(v);
                  if (v) loadDesignPreview();
                  else clearDesignPreview();
                }}
                accessibilityLabel="Design preview data"
              />
            }
          />
        </Card>
      )}
    </Screen>
  );
}
