import { useCallback, useMemo, useState } from 'react';
import { useFocusEffect } from 'expo-router';
import { Alert, Linking, TextInput, View } from 'react-native';
import { Check, ChevronDown, Inbox, Info, Search, Trash, X } from 'lucide-react-native';
import { control, radius, space, type, useTheme } from '@/theme';
import { Button, Card, EmptyState, PressableScale, PrivacyCard, Reveal, Row, Screen, SectionHeader, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { FeatureMenu, FeatureMenuButton } from '@/components/FeatureMenu';
import { FeaturePanelButtons, type FeaturePanel } from '@/components/FeaturePanelButtons';
import {
  NotifyChoiceRow,
  NotifyHealthCard,
  NotifyHeldCard,
  NotifyPersonRow,
  NotifyPriorityCard,
  NotifySmallButton,
  NotifyTile,
  NotifyWhyList,
} from '@/components/NotifyCards';
import { setState, useAttune } from '@/state/store';
import { getAttuneNative } from '../../../modules/attune-native';
import { refreshNotifications } from '@/state/nativeHydration';
import { mapInboxEntry, mapKeptRecord } from '@/state/notifyMapping';
import { appDisplayName } from '@/lib/appDisplayName';
import { haptic } from '@/lib/haptics';
import type { RankedNotification } from '@/state/types';

const STATE_LABEL: Record<RankedNotification['state'], string> = {
  active: 'Waiting',
  opened: 'Opened',
  replied: 'Replied',
  dismissed: 'Dismissed',
  read_elsewhere: 'Read in the app',
};
const KEEP_REASON: Record<string, string> = {
  meaning_uncertain_preserve_original: 'The latest message did not provide enough evidence to reroute it.',
  uncertain_left_in_place: 'Attune was not sure, so it left this where the app put it.',
  within_priority_band: 'Neither urgent nor noise, so it stays in the app.',
  protected_category: 'Calls, alarms, navigation and media are never touched.',
  ongoing_notification: 'Ongoing notifications are never touched.',
  missing_open_original_fallback: 'Looked important, but the app gave no way to open it from Attune.',
  priority_channel_blocked: 'Looked important, but the Priority channel is blocked in settings.',
  attune_post_permission_unavailable: 'Attune is not allowed to post notifications.',
  inbox_storage_unavailable: 'Secure storage was unavailable, so Attune did not take it out of the shade.',
  unhandled_bundled_messages: 'Multiple unread messages were already bundled in this chat, so Attune left them together in the app.',
  bundled_original: 'Android kept the unread chat together.',
  priority_kept_in_android: 'Also shown in Priority now.',
  reviewed_original: 'Existing alert kept in Android.',
  recovered_left_in_place: 'Attune ranked this existing alert and kept it in Android notifications.',
  delivery_window_elapsed: 'Attune ranked this after the alert window, so it kept the original.',
  you_replied: 'You already replied in the chat.',
};

function grant() {
  const fallback = () => Linking.openSettings().catch(() => {});
  try {
    Linking.sendIntent('android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS').catch(fallback);
  } catch {
    fallback();
  }
}

/** Replaces one item with the native result so the screen shows what Android actually did. */
function replaceItem(id: string, next: RankedNotification) {
  setState((s) => ({ notifications: s.notifications.map((item) => (item.id === id ? next : item)) }));
}

export default function NotifyScreen() {
  const { c, feature } = useTheme();
  const a = feature('notify');
  const items = useAttune((s) => s.notifications);
  const people = useAttune((s) => s.notifyPeople);
  const health = useAttune((s) => s.notifyHealth);
  const access = useAttune((s) => s.permissions.notificationAccess);
  const [notes, setNotes] = useState<Record<string, string>>({});
  const [openGroups, setOpenGroups] = useState<Record<string, boolean>>({});
  const [peopleQuery, setPeopleQuery] = useState('');
  const [peopleFilter, setPeopleFilter] = useState<'all' | 'always_priority' | 'quiet'>('all');
  const [view, setView] = useState<FeaturePanel | 'inbox'>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const panel = view === 'inbox' ? null : view;
  const native = getAttuneNative();
  useFocusEffect(useCallback(() => {
    void getAttuneNative()?.reviewVisibleNotifications?.().catch(() => {});
    void refreshNotifications();
  }, []));

  const priority = useMemo(() => items.filter((n) => n.verdict === 'priority' && n.state === 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const kept = useMemo(() => items.filter((n) => n.verdict === 'original' && n.state === 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const handled = useMemo(() => items.filter((n) => n.state !== 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const groups = useMemo(() => {
    const m = new Map<string, RankedNotification[]>();
    items.filter((n) => n.verdict === 'digest' && n.state === 'active').forEach((n) => m.set(n.app, [...(m.get(n.app) ?? []), n]));
    return [...m.entries()].sort((x, y) => y[1].length - x[1].length);
  }, [items]);

  const heldCount = groups.reduce((total, [, list]) => total + list.length, 0);

  const filteredPeople = useMemo(() => {
    const q = peopleQuery.trim().toLowerCase();
    return people.filter((p) => {
      if (peopleFilter !== 'all' && p.rule !== peopleFilter) return false;
      if (!q) return true;
      return p.name.toLowerCase().includes(q) || (p.app?.toLowerCase().includes(q) ?? false);
    });
  }, [people, peopleFilter, peopleQuery]);

  const clearGroup = async (list: RankedNotification[]) => {
    if (!native || list.length === 0) return;
    haptic.warn();
    const results = await Promise.all(list.map((n) => native.deleteNotificationRecord(n.id).catch(() => false)));
    const removedIds = new Set(list.filter((_, idx) => results[idx]).map((n) => n.id));
    if (removedIds.size > 0) {
      setState((s) => ({ notifications: s.notifications.filter((item) => !removedIds.has(item.id)) }));
    }
    void refreshNotifications();
  };

  const note = (id: string, text: string) => setNotes((p) => ({ ...p, [id]: text }));

  const feedback = async (n: RankedNotification, important: boolean) => {
    if (important) haptic.success();
    else haptic.warn();
    if (!native) {
      note(n.id, 'Feedback is saved on the Android app only.');
      return;
    }
    try {
      const result = await native.submitNotificationFeedback(n.id, important ? 'MARKED_IMPORTANT' : 'MARKED_NOT_IMPORTANT');
      if (!result) {
        note(n.id, 'This message is no longer stored, so the feedback was not saved.');
        return;
      }
      const next = 'notificationId' in result ? mapInboxEntry(result) : mapKeptRecord(result);
      replaceItem(n.id, next);
      const where = next.verdict === 'priority' ? 'kept in Priority' : next.verdict === 'digest' ? 'kept in Held for later' : 'left in place';
      note(n.id, `Feedback saved. This message is ${where}.`);
    } catch {
      note(n.id, 'Could not save feedback. Try again.');
    } finally {
      void refreshNotifications();
    }
  };

  const runForItem = async (
    id: string,
    hapticKind: 'toggle' | 'warn',
    task: (mod: NonNullable<ReturnType<typeof getAttuneNative>>) => Promise<void>,
  ) => {
    if (!native) return;
    haptic[hapticKind]();
    try {
      await task(native);
    } finally {
      void refreshNotifications();
    }
  };

  const open = (n: RankedNotification) =>
    runForItem(n.id, 'toggle', async (mod) => {
      const result = await mod.openNotification(n.id).catch(() => 'unavailable');
      if (result === 'opened_app') note(n.id, `Opened ${appDisplayName(n.app)}. The exact chat link is gone after a restart, so find the chat there.`);
      if (result === 'unavailable') note(n.id, `${appDisplayName(n.app)} could not be opened from here.`);
    });

  const markRead = (n: RankedNotification) =>
    runForItem(n.id, 'toggle', async (mod) => {
      if (!await mod.markNotificationRead(n.id).catch(() => false)) {
        note(n.id, 'Could not mark this message as read. Open it in the original app.');
      }
    });

  const dismissOriginal = (n: RankedNotification) =>
    runForItem(n.id, 'warn', async (mod) => {
      const dismissed = await mod.dismissOriginalNotification?.(n.id, n.postedAt).catch(() => false);
      if (!dismissed) {
        note(n.id, 'This alert may have changed or be protected by Android.');
        void mod.reviewVisibleNotifications?.().catch(() => {});
      }
    });

  const remove = (n: RankedNotification) =>
    runForItem(n.id, 'warn', async (mod) => {
      if (!await mod.deleteNotificationRecord(n.id).catch(() => false)) {
        note(n.id, 'Could not delete this message. Try again.');
        return;
      }
      setState((s) => ({ notifications: s.notifications.filter((item) => item.id !== n.id) }));
    });

  const confirmClear = (kind: 'all' | 'learning') => {
    Alert.alert(
      kind === 'all' ? 'Delete all Priority Inbox data?' : 'Reset what Attune learned?',
      kind === 'all'
        ? 'Held and priority messages, rankings, tags, rules and learned preferences are deleted from this phone. This cannot be undone.'
        : 'Tags, chat rules and everything learned from your taps are deleted. Messages stay.',
      [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Delete',
          style: 'destructive',
          onPress: async () => {
            if (!native) return;
            const cleared = await (kind === 'all' ? native.clearNotificationRecords() : native.clearNotificationLearning()).catch(() => false);
            if (!cleared) Alert.alert('Could not finish deleting Priority Inbox data', 'Try again.');
            if (cleared && kind === 'all') setState({ notifications: [], notifyPeople: [] });
            void refreshNotifications();
          },
        },
      ],
    );
  };

  const visiblePeople = filteredPeople.slice(0, 30);
  const seriousHealthIssues = useMemo(
    () => (health?.issues ?? []).filter((issue) => issue !== 'battery_optimised'),
    [health],
  );

  return (
    <Screen
      compact
      back
      title="Priority Inbox"
      hero={<FeatureHero feature="notify" onGrant={grant} />}
      action={<FeatureMenuButton label="Priority Inbox options" open={menuOpen} onPress={() => setMenuOpen(true)} />}
    >
      {seriousHealthIssues.length > 0 && health && panel !== 'settings' && (
        <NotifyHealthCard issues={seriousHealthIssues} lastEventAt={health.lastEventAt} />
      )}
      <Card style={{ gap: space[3] }}>
        <Row title="Priority now" trailing={<Text tabular>{priority.length.toLocaleString()}</Text>} />
        <Row title="Held for later" trailing={<Text tabular>{heldCount.toLocaleString()}</Text>} last />
        <Button
          full
          variant="secondary"
          label={view === 'inbox' ? 'Hide messages' : 'View messages'}
          onPress={() => setView(view === 'inbox' ? null : 'inbox')}
        />
      </Card>

      <FeaturePanelButtons panel={panel} onSelect={setView} />

      {view === 'inbox' && (<>
        <SectionHeader title="Priority now" />
        {priority.length === 0 ? (
          <Reveal>
            <Card>
              <EmptyState
                icon={<Inbox size={control.iconLarge} color={a.text} strokeWidth={control.stroke} />}
                title={access === 'granted' ? 'No priority messages' : 'Notification access required'}
                body={access === 'granted' ? '' : 'Enable access in Android settings.'}
              />
            </Card>
          </Reveal>
        ) : (
          priority.map((n, i) => (
            <Reveal key={n.id} index={i}>
              <NotifyPriorityCard
                n={n}
                note={notes[n.id]}
                onOpen={() => open(n)}
                onMarkRead={() => markRead(n)}
                onFeedback={(up) => feedback(n, up)}
                onDelete={() => remove(n)}
                onReplied={(result) => note(n.id, result)}
              />
            </Reveal>
          ))
        )}

        <SectionHeader title="Held for later" />
        {groups.length === 0 ? (
          <Card>
            <EmptyState title="Nothing held" />
          </Card>
        ) : (
          <View style={{ gap: space[3] }}>
            {groups.map(([app, list]) => {
              const isOpen = !!openGroups[app];
              return (
                <Card key={app}>
                  <PressableScale
                    accessibilityLabel={`${appDisplayName(app)}, ${list.length} held. ${isOpen ? 'Collapse' : 'Expand'}`}
                    accessibilityState={{ expanded: isOpen }}
                    onPress={() => setOpenGroups((p) => ({ ...p, [app]: !p[app] }))}
                    scaleTo={0.985}
                    style={{ flexDirection: 'row', alignItems: 'center', paddingVertical: space[4], gap: space[3] }}
                  >
                    <Text variant="bodyMedium" style={{ flex: 1, minWidth: 0 }}>
                      {appDisplayName(app)}
                    </Text>
                    <Text variant="numeral" tone="secondary">
                      {list.length}
                    </Text>
                    <View style={{ transform: [{ rotate: isOpen ? '180deg' : '0deg' }] }}>
                      <ChevronDown size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
                    </View>
                  </PressableScale>
                  {isOpen && (
                    <View style={{ gap: space[5], paddingBottom: space[4] }}>
                      {list.length > 1 && (
                        <View style={{ flexDirection: 'row', justifyContent: 'flex-end' }}>
                          <PressableScale onPress={() => clearGroup(list)} hitSlop={control.hitSlop} accessibilityLabel={`Clear all ${list.length} held from ${appDisplayName(app)}`}>
                            <Text variant="caption" tone="secondary">Clear all ({list.length})</Text>
                          </PressableScale>
                        </View>
                      )}
                      {list.map((n) => (
                        <NotifyHeldCard key={n.id} n={n} note={notes[n.id]} onOpen={() => open(n)} onImportant={() => feedback(n, true)} onDelete={() => remove(n)} />
                      ))}
                    </View>
                  )}
                </Card>
              );
            })}
          </View>
        )}
      </>)}

      {panel === 'history' && (<>
        {kept.length === 0 && handled.length === 0 && (
          <Card><EmptyState title="No inbox history yet" /></Card>
        )}

        {kept.length > 0 && (
          <>
            <SectionHeader title="Active in Android" />
            <View style={{ gap: space[3] }}>
              {kept.map((n) => (
                <NotifyTile key={n.id} n={n}>
                  <Text variant="caption" tone="tertiary">
                    {(n.adaptationReason && KEEP_REASON[n.adaptationReason]) ?? 'Left where the app put it.'} Score {Math.round(n.score * 100)}.
                  </Text>
                  <NotifyWhyList n={n} />
                  <NotifySmallButton
                    label="Dismiss from Android"
                    icon={<Trash size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />}
                    fg={c.text}
                    bg={c.surfaceRaised}
                    onPress={() => dismissOriginal(n)}
                  />
                  {notes[n.id] ? (
                    <Text variant="caption" color={a.text}>{notes[n.id]}</Text>
                  ) : (
                    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
                      <NotifySmallButton label="Important" icon={<Check size={control.iconSmall} color={a.text} strokeWidth={control.stroke} />} fg={a.text} bg={a.soft} onPress={() => feedback(n, true)} haptics={false} />
                      <NotifySmallButton label="Not important" icon={<X size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />} fg={c.textSecondary} bg={c.surfaceRaised} onPress={() => feedback(n, false)} haptics={false} />
                    </View>
                  )}
                </NotifyTile>
              ))}
            </View>
          </>
        )}

        {handled.length > 0 && (
          <>
            <SectionHeader title="Recently handled" />
            <View style={{ gap: space[3] }}>
              {handled.map((n) => (
                <NotifyTile key={n.id} n={n} subtitle={n.verdict === 'original' ? 'Removed from Android' : STATE_LABEL[n.state]}>
                  <NotifySmallButton
                    label="Delete from history"
                    icon={<Trash size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />}
                    fg={c.text}
                    bg={c.surfaceRaised}
                    onPress={() => remove(n)}
                  />
                </NotifyTile>
              ))}
            </View>
          </>
        )}
      </>)}

      {panel === 'settings' && (<>
        {health && health.issues.length > 0 && <NotifyHealthCard issues={health.issues} lastEventAt={health.lastEventAt} />}

        <SectionHeader title="Chats and people" />
        <Card>
          {people.length === 0 ? (
            <EmptyState icon={<Info size={control.icon} color={a.text} strokeWidth={control.stroke} />} title="No chats yet" />
          ) : (
            <View style={{ gap: space[4] }}>
              <View
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: space[2],
                  minHeight: control.touchTarget,
                  paddingHorizontal: space[3],
                  borderRadius: radius.md,
                  backgroundColor: c.surfaceRaised,
                  borderWidth: control.hairline,
                  borderColor: c.border,
                }}
              >
                <Search size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
                <TextInput
                  value={peopleQuery}
                  onChangeText={setPeopleQuery}
                  placeholder="Search chats or people"
                  placeholderTextColor={c.textTertiary}
                  accessibilityLabel="Search chats or people"
                  style={{ flex: 1, fontSize: type.callout.fontSize, color: c.text, paddingVertical: space[2] }}
                />
                {peopleQuery.length > 0 && (
                  <PressableScale onPress={() => setPeopleQuery('')} hitSlop={control.hitSlop} accessibilityLabel="Clear search">
                    <X size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
                  </PressableScale>
                )}
              </View>
              <NotifyChoiceRow
                options={[
                  { value: 'all', label: 'All' },
                  { value: 'always_priority', label: 'Always priority' },
                  { value: 'quiet', label: 'Quiet' },
                ]}
                value={peopleFilter}
                onChange={setPeopleFilter}
                accent={a.text}
                soft={a.soft}
                border={c.border}
              />
              {filteredPeople.length === 0 ? (
                <Text variant="callout" tone="tertiary">No matching chats.</Text>
              ) : (
                <View>
                  {visiblePeople.map((p, idx) => (
                    <NotifyPersonRow key={p.key} person={p} last={idx === visiblePeople.length - 1} />
                  ))}
                  {filteredPeople.length > visiblePeople.length && (
                    <Text variant="caption" tone="tertiary" style={{ paddingTop: space[3] }}>
                      Showing {visiblePeople.length} of {filteredPeople.length} chats. Search to find others.
                    </Text>
                  )}
                </View>
              )}
            </View>
          )}
        </Card>

        <PrivacyCard
          senses="Notification titles, messages, senders and timestamps on this phone."
          stays="Encrypted locally with Android Keystore for up to 7 days, along with sender/chat rules you choose."
          never="Raw message text, sender names or chat titles never leave your phone."
          onWipe={() => confirmClear('all')}
        />

        <Card>
          <View style={{ gap: space[3] }}>
            <Text variant="title3">Learning data</Text>
            <Text variant="callout" tone="secondary">
              Deleting a message also clears its learning history.
            </Text>
            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
              <NotifySmallButton label="Reset learning" fg={c.text} bg={c.surfaceRaised} onPress={() => confirmClear('learning')} />
            </View>
          </View>
        </Card>
      </>)}

      <FeatureMenu label="Priority Inbox options" open={menuOpen} onClose={() => setMenuOpen(false)}>
        <Row title="Notification access" onPress={() => { setMenuOpen(false); grant(); }} />
        <Row title="Android notification settings" onPress={async () => {
          setMenuOpen(false);
          const opened = await native?.openSettings('app_notifications').catch(() => false);
          if (!opened) await Linking.openSettings().catch(() => {});
        }} />
        <Row title="Privacy" last onPress={() => {
          setMenuOpen(false);
          Alert.alert('Inbox privacy', 'Message text stays on this phone. Priority and held messages are encrypted and kept for up to 7 days.');
        }} />
      </FeatureMenu>
    </Screen>
  );
}
