import { useState } from 'react';
import { Alert, Keyboard, Linking, TextInput, View } from 'react-native';
import { Keyboard as KeyboardIcon } from 'lucide-react-native';
import { control, radius, space, type, useTheme } from '@/theme';
import { Button, Card, Row, Screen, Text } from '@/ui';
import { FeatureMenu, FeatureMenuButton } from '@/components/FeatureMenu';
import { FederatedKeyboardRow } from '@/components/FederatedKeyboardRow';
import { setState, useAttune } from '@/state/store';
import { getAttuneNative } from '../../../modules/attune-native';

function openKeyboardSettings() {
  const fallback = () => Linking.openSettings().catch(() => {});
  try {
    Linking.sendIntent('android.settings.INPUT_METHOD_SETTINGS').catch(fallback);
  } catch {
    fallback();
  }
}

async function switchKeyboard() {
  const opened = await getAttuneNative()?.showKeyboardPicker?.().catch(() => false);
  if (!opened) openKeyboardSettings();
}

export default function KeyboardScreen() {
  const { c, feature } = useTheme();
  const a = feature('keyboard');
  const kb = useAttune((s) => s.keyboard);
  const [menuOpen, setMenuOpen] = useState(false);
  const [historyOpen, setHistoryOpen] = useState(false);
  const closeMenu = () => setMenuOpen(false);
  const openMenu = () => {
    Keyboard.dismiss();
    setMenuOpen(true);
  };

  const deleteLearning = async () => {
    const native = getAttuneNative();
    if (!native || await native.clearKeyboardLearning().catch(() => false) === false) {
      Alert.alert('Could not clear learned words');
      return;
    }
    setState((s) => (s.keyboard ? {
      keyboard: {
        ...s.keyboard,
        wordsLearned: 0,
        correctionsAvoided: 0,
        keystrokesSaved: 0,
        languageMix: { english: 0, hinglish: 0, other: 0 },
        federated: { joined: false, rounds: 0, modelVersion: null, lastSync: null, epsilon: null },
      },
    } : {}));
  };

  const confirmDelete = () => {
    closeMenu();
    Alert.alert('Clear learned words?', 'This resets your keyboard learning and typing stats.', [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Clear', style: 'destructive', onPress: deleteLearning },
    ]);
  };

  return (
    <Screen compact fixed back title="Attune Keyboard"
      action={<FeatureMenuButton label="Keyboard options" open={menuOpen} onPress={openMenu} />}>
      <Button
        label="Switch keyboard"
        full
        onPress={switchKeyboard}
        icon={<KeyboardIcon size={control.icon} color={c.onAccent} strokeWidth={control.stroke} />}
      />
      <Card style={{ display: historyOpen ? 'none' : 'flex', gap: space[3], flexShrink: 1, padding: space[4] }}>
        <Text variant="bodyMedium">Try it</Text>
        <TextInput
          multiline
          placeholder="Type in Hinglish"
          placeholderTextColor={c.textSecondary}
          selectionColor={a.base}
          autoCorrect
          autoCapitalize="none"
          accessibilityLabel="Typing pad"
          style={{
            ...type.body,
            height: space[10] * 3,
            minHeight: control.touchTarget,
            flexShrink: 1,
            paddingHorizontal: space[4],
            paddingVertical: space[3],
            borderRadius: radius.md,
            backgroundColor: c.surfaceRaised,
            color: c.text,
            borderWidth: control.hairline,
            borderColor: c.borderStrong,
            textAlignVertical: 'top',
          }}
        />
      </Card>

      {historyOpen && (
        <Card style={{ paddingVertical: space[2] }}>
          {kb ? (
            <>
              <Row title="Words learned" trailing={<Text tabular>{kb.wordsLearned.toLocaleString()}</Text>} />
              <Row title="Keystrokes saved" trailing={<Text tabular>{kb.keystrokesSaved.toLocaleString()}</Text>} />
              <Row title="Corrections avoided" trailing={<Text tabular>{kb.correctionsAvoided.toLocaleString()}</Text>} last />
            </>
          ) : <Text variant="callout" tone="secondary">No typing stats yet</Text>}
        </Card>
      )}

      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[3] }}>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Button full label={historyOpen ? 'Hide history' : 'History'} variant="secondary" onPress={() => {
            Keyboard.dismiss();
            setHistoryOpen((open) => !open);
          }} />
        </View>
        <View style={{ flex: 1, minWidth: space[10] * 3 }}>
          <Button full label="Settings" variant="secondary" onPress={openMenu} />
        </View>
      </View>

      <FeatureMenu label="keyboard options" open={menuOpen} onClose={closeMenu}>
        <Row title="Manage keyboards" onPress={() => { closeMenu(); openKeyboardSettings(); }} />
        <FederatedKeyboardRow />
        <Row title="Privacy" onPress={() => {
          closeMenu();
          Alert.alert('Keyboard privacy', 'Suggestions run on this phone. Learned words are encrypted. You can clear them here.');
        }} />
        <Row title="Clear learned words" onPress={confirmDelete} last />
      </FeatureMenu>
    </Screen>
  );
}
