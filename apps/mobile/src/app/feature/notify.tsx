import { useMemo, useState, type ReactNode } from 'react';
import { Alert, Linking, TextInput, View } from 'react-native';
import { Bell, Check, CheckCheck, ChevronDown, ExternalLink, Inbox, Info, Reply, Search, Send, Trash, TriangleAlert, X } from 'lucide-react-native';
import { control, layout, radius, space, type, useTheme } from '@/theme';
import { Card, EmptyState, PressableScale, PrivacyCard, Reveal, Screen, SectionHeader, Text } from '@/ui';
import { FeatureHero } from '@/components/FeatureHero';
import { setState, useAttune } from '@/state/store';
import { getAttuneNative } from '../../../modules/attune-native';
import { refreshNotifications } from '@/state/nativeHydration';
import { HEALTH_ISSUES, mapInboxEntry, mapKeptRecord, mapPerson } from '@/state/notifyMapping';
import { requestPostNotifications } from '@/state/permissionInfo';
import { ago } from '@/lib/format';
import { appDisplayName } from '@/lib/appDisplayName';
import { haptic } from '@/lib/haptics';
import type { ChatRule, NotifyPerson, RankedNotification, SenderTier } from '@/state/types';

const TIER_LABEL: Record<SenderTier, string> = { family: 'Family', close: 'Close', class: 'Class', work: 'Work', unknown: 'None' };
const RULE_LABEL: Record<ChatRule, string> = { auto: 'Auto', always_priority: 'Always priority', quiet: 'Quiet' };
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
  you_replied: 'You already replied in the chat.',
};

const INITIAL_SECONDARY_LIMIT = 3;
const INITIAL_PEOPLE_LIMIT = 8;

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

function formatIntent(intent: string): string {
  const trimmed = intent.trim();
  if (!trimmed) return 'Uncertain';
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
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
  const [showAllKept, setShowAllKept] = useState(false);
  const [showAllHandled, setShowAllHandled] = useState(false);
  const [showAllPeople, setShowAllPeople] = useState(false);
  const [peopleQuery, setPeopleQuery] = useState('');
  const [peopleFilter, setPeopleFilter] = useState<'all' | 'always_priority' | 'quiet'>('all');
  const native = getAttuneNative();

  const priority = useMemo(() => items.filter((n) => n.verdict === 'priority' && n.state === 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const kept = useMemo(() => items.filter((n) => n.verdict === 'original' && n.state === 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const handled = useMemo(() => items.filter((n) => n.verdict !== 'original' && n.state !== 'active').sort((x, y) => y.postedAt - x.postedAt), [items]);
  const groups = useMemo(() => {
    const m = new Map<string, RankedNotification[]>();
    items.filter((n) => n.verdict === 'digest' && n.state === 'active').forEach((n) => m.set(n.app, [...(m.get(n.app) ?? []), n]));
    return [...m.entries()].sort((x, y) => y[1].length - x[1].length);
  }, [items]);

  const filteredPeople = useMemo(() => {
    const q = peopleQuery.trim().toLowerCase();
    return people.filter((p) => {
      if (peopleFilter !== 'all' && p.rule !== peopleFilter) return false;
      if (!q) return true;
      return p.name.toLowerCase().includes(q) || (p.app?.toLowerCase().includes(q) ?? false);
    });
  }, [people, peopleFilter, peopleQuery]);

  const visibleKept = showAllKept ? kept : kept.slice(0, INITIAL_SECONDARY_LIMIT);
  const visibleHandled = showAllHandled ? handled : handled.slice(0, INITIAL_SECONDARY_LIMIT);
  const visiblePeople = showAllPeople ? filteredPeople : filteredPeople.slice(0, INITIAL_PEOPLE_LIMIT);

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

  const open = async (n: RankedNotification) => {
    if (!native) return;
    haptic.toggle();
    const result = await native.openNotification(n.id).catch(() => 'unavailable');
    if (result === 'opened_app') note(n.id, `Opened ${appDisplayName(n.app)}. The exact chat link is gone after a restart, so find the chat there.`);
    if (result === 'unavailable') note(n.id, `${appDisplayName(n.app)} could not be opened from here.`);
    void refreshNotifications();
  };

  const markRead = async (n: RankedNotification) => {
    if (!native) return;
    haptic.toggle();
    if (!await native.markNotificationRead(n.id).catch(() => false)) {
      note(n.id, 'Could not mark this message as read. Open it in the original app.');
    }
    void refreshNotifications();
  };

  const remove = async (n: RankedNotification) => {
    if (!native) return;
    haptic.warn();
    if (!await native.deleteNotificationRecord(n.id).catch(() => false)) {
      note(n.id, 'Could not delete this message. Try again.');
      return;
    }
    setState((s) => ({ notifications: s.notifications.filter((item) => item.id !== n.id) }));
    void refreshNotifications();
  };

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

  return (
    <Screen compact back title="Priority Inbox" hero={<FeatureHero feature="notify" onGrant={grant} />}>
      {health && health.issues.length > 0 && <HealthCard issues={health.issues} lastEventAt={health.lastEventAt} />}

      <SectionHeader title="Priority now" />
      {priority.length === 0 ? (
        <Reveal>
          <Card>
            <EmptyState
              icon={<Inbox size={control.iconLarge} color={a.text} strokeWidth={control.stroke} />}
              title={access === 'granted' ? 'No priority messages' : 'Notification access required'}
              body={
                access === 'granted'
                  ? 'Important messages appear here and trigger an Attune alert as soon as they arrive.'
                  : 'Attune reads notification text on this phone to rank it. Enable access in Android settings.'
              }
            />
          </Card>
        </Reveal>
      ) : (
        <View style={{ gap: space[3] }}>
          {priority.map((n, i) => (
            <Reveal key={n.id} index={i}>
              <MessageCard
                n={n}
                note={notes[n.id]}
                onOpen={() => open(n)}
                onMarkRead={() => markRead(n)}
                onFeedback={(up) => feedback(n, up)}
                onDelete={() => remove(n)}
                onReplied={(result) => note(n.id, result)}
              />
            </Reveal>
          ))}
        </View>
      )}

      <SectionHeader title="Held for later" />
      {groups.length === 0 ? (
        <Card>
          <EmptyState
            title="Nothing held"
            body="Low-priority notifications Attune is confident about are consolidated into one quiet summary."
          />
        </Card>
      ) : (
        <View style={{ gap: space[3] }}>
          {groups.map(([app, list]) => {
            const isOpen = !!openGroups[app];
            return (
              <Card key={app} padded={false}>
                <PressableScale
                  accessibilityRole="button"
                  accessibilityLabel={`${appDisplayName(app)}, ${list.length} held. ${isOpen ? 'Collapse' : 'Expand'}`}
                  accessibilityState={{ expanded: isOpen }}
                  onPress={() => setOpenGroups((p) => ({ ...p, [app]: !p[app] }))}
                  scaleTo={0.985}
                  style={{
                    flexDirection: 'row',
                    alignItems: 'center',
                    minHeight: control.touchTarget,
                    paddingHorizontal: layout.cardPadding,
                    paddingVertical: space[4],
                    gap: space[3],
                  }}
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
                  <View
                    style={{
                      gap: space[3],
                      paddingHorizontal: space[4],
                      paddingTop: space[3],
                      paddingBottom: space[4],
                      backgroundColor: c.surfaceRaised,
                      borderTopWidth: control.hairline,
                      borderTopColor: c.border,
                    }}
                  >
                    {list.length > 1 && (
                      <View style={{ flexDirection: 'row', justifyContent: 'flex-end' }}>
                        <PressableScale
                          onPress={() => clearGroup(list)}
                          accessibilityLabel={`Clear all ${list.length} held from ${appDisplayName(app)}`}
                          style={{ minHeight: control.touchTarget, justifyContent: 'center', paddingHorizontal: space[2] }}
                        >
                          <Text variant="caption" tone="secondary">Clear all ({list.length})</Text>
                        </PressableScale>
                      </View>
                    )}
                    {list.map((n) => (
                      <CompactMessage key={n.id} n={n} note={notes[n.id]} onOpen={() => open(n)} onImportant={() => feedback(n, true)} onDelete={() => remove(n)} />
                    ))}
                  </View>
                )}
              </Card>
            );
          })}
        </View>
      )}

      {kept.length > 0 && (
        <>
          <SectionHeader
            title="Left in place"
            action={kept.length > INITIAL_SECONDARY_LIMIT ? (showAllKept ? 'Show fewer' : `Show all (${kept.length})`) : undefined}
            onAction={kept.length > INITIAL_SECONDARY_LIMIT ? () => setShowAllKept((v) => !v) : undefined}
          />
          <View style={{ gap: space[3] }}>
            {visibleKept.map((n) => (
              <NotificationTile key={n.id} n={n} subtitle={n.text ? undefined : 'Left in Android notifications'}>
                <Text variant="caption" tone="tertiary">
                  {(n.adaptationReason && KEEP_REASON[n.adaptationReason]) ?? 'Left where the app put it.'} Score {Math.round(n.score * 100)}.
                </Text>
                <WhyList n={n} />
                {notes[n.id] && (
                  <Text variant="caption" color={a.text}>{notes[n.id]}</Text>
                )}
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
                  <SmallButton label="Important" icon={<Check size={14} color={a.text} strokeWidth={2} />} fg={a.text} bg={a.soft} onPress={() => feedback(n, true)} />
                  <SmallButton label="Not important" icon={<X size={14} color={c.textSecondary} strokeWidth={2} />} fg={c.textSecondary} bg={c.surfaceRaised} onPress={() => feedback(n, false)} />
                </View>
              </NotificationTile>
            ))}
          </View>
        </>
      )}

      {handled.length > 0 && (
        <>
          <SectionHeader
            title="Recently handled"
            action={handled.length > INITIAL_SECONDARY_LIMIT ? (showAllHandled ? 'Show fewer' : `Show all (${handled.length})`) : undefined}
            onAction={handled.length > INITIAL_SECONDARY_LIMIT ? () => setShowAllHandled((v) => !v) : undefined}
          />
          <View style={{ gap: space[3] }}>
            {visibleHandled.map((n) => (
              <NotificationTile key={n.id} n={n} subtitle={STATE_LABEL[n.state]}>
                <SmallButton
                  label="Delete"
                  icon={<Trash size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />}
                  fg={c.text}
                  bg={c.surfaceRaised}
                  onPress={() => remove(n)}
                />
              </NotificationTile>
            ))}
          </View>
        </>
      )}

      <SectionHeader
        title="Chats and people"
        action={filteredPeople.length > INITIAL_PEOPLE_LIMIT ? (showAllPeople ? 'Show fewer' : `Show all (${filteredPeople.length})`) : undefined}
        onAction={filteredPeople.length > INITIAL_PEOPLE_LIMIT ? () => setShowAllPeople((v) => !v) : undefined}
      />
      <Card>
        {people.length === 0 ? (
          <EmptyState
            icon={<Info size={control.icon} color={a.text} strokeWidth={control.stroke} />}
            title="No chats yet"
            body="Chats appear here after their first notification arrives so you can set priority tags or quiet rules."
          />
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
                <PressableScale
                  onPress={() => setPeopleQuery('')}
                  accessibilityLabel="Clear search"
                  style={{ width: control.touchTarget, height: control.touchTarget, alignItems: 'center', justifyContent: 'center' }}
                >
                  <X size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
                </PressableScale>
              )}
            </View>
            <ChoiceRow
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
                  <PersonRow key={p.key} person={p} last={idx === visiblePeople.length - 1} />
                ))}
              </View>
            )}
          </View>
        )}
      </Card>

      <View accessible style={{ flexDirection: 'row', gap: space[4], padding: layout.cardPadding, borderRadius: radius.lg, backgroundColor: a.soft }}>
        <Info size={control.icon} color={a.text} strokeWidth={control.stroke} style={{ marginTop: space[1] }} />
        <Text variant="callout" style={{ flex: 1 }}>
          Mute noisy groups in WhatsApp. Attune becomes their smart sound: it still sees each message and alerts you only for the ones that matter.
        </Text>
      </View>

      <Card>
        <View style={{ gap: space[3] }}>
          <Text variant="title3">Your data</Text>
          <Text variant="callout" tone="secondary">
            Deleting a message also clears its learning history.
          </Text>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
            <SmallButton label="Reset learning" fg={c.text} bg={c.surfaceRaised} onPress={() => confirmClear('learning')} />
            <SmallButton label="Delete all notification data" fg={c.danger} bg={c.surfaceRaised} onPress={() => confirmClear('all')} />
          </View>
        </View>
      </Card>

      <PrivacyCard
        senses="Sender, chat and message text from notifications, read on this phone."
        stays="Held and priority messages are encrypted with a key in the Android Keystore and deleted after 7 days. Rankings store only scores and generic reasons, never text."
        never="Message text is never uploaded, logged or shared. Tags and learning stay on this phone."
      />
    </Screen>
  );
}

function HealthCard({ issues, lastEventAt }: { issues: string[]; lastEventAt: number | null }) {
  const { c } = useTheme();
  const native = getAttuneNative();
  const fix = async (issue: string) => {
    const setting = HEALTH_ISSUES[issue]?.setting;
    if (issue === 'post_permission_missing') {
      await requestPostNotifications();
    } else if (setting && native) {
      await native.openSettings(setting).catch(() => false);
    }
    void refreshNotifications();
  };
  const serious = issues.filter((issue) => issue !== 'battery_optimised');
  return (
    <Card>
      <View style={{ gap: space[3] }}>
        <View style={{ flexDirection: 'row', gap: space[2], alignItems: 'center' }}>
          <TriangleAlert size={control.iconSmall} color={serious.length > 0 ? c.danger : c.textSecondary} strokeWidth={control.stroke} />
          <Text variant="title3">{serious.length > 0 ? 'Priority Inbox needs attention' : 'One suggestion'}</Text>
        </View>
        {issues.map((issue, idx) => (
          <View
            key={issue}
            style={{
              gap: space[2],
              paddingTop: idx === 0 ? 0 : space[3],
              borderTopWidth: idx === 0 ? 0 : control.hairline,
              borderTopColor: c.border,
            }}
          >
            <Text variant="callout" tone="secondary">{HEALTH_ISSUES[issue]?.text ?? issue}</Text>
            {(HEALTH_ISSUES[issue]?.setting || issue === 'post_permission_missing') && (
              <SmallButton label="Fix in settings" fg={c.text} bg={c.surfaceRaised} onPress={() => fix(issue)} />
            )}
          </View>
        ))}
        {lastEventAt && (
          <Text variant="caption" tone="tertiary">Last notification seen {ago(lastEventAt)}.</Text>
        )}
      </View>
    </Card>
  );
}

function MessageCard({
  n,
  note,
  onOpen,
  onMarkRead,
  onFeedback,
  onDelete,
  onReplied,
}: {
  n: RankedNotification;
  note?: string;
  onOpen: () => void;
  onMarkRead: () => void;
  onFeedback: (important: boolean) => void;
  onDelete: () => void;
  onReplied: (result: string) => void;
}) {
  const { c, feature } = useTheme();
  const a = feature('notify');
  const [replying, setReplying] = useState(false);
  const [draft, setDraft] = useState('');
  const [sending, setSending] = useState(false);

  const send = async () => {
    const native = getAttuneNative();
    if (!native || !draft.trim()) return;
    setSending(true);
    const result = await native.replyToNotification(n.id, draft).catch(() => 'failed');
    setSending(false);
    if (result === 'sent') {
      haptic.success();
      setDraft('');
      setReplying(false);
      onReplied(`Sent through ${appDisplayName(n.app)}.`);
    } else {
      onReplied(
        result === 'unavailable'
          ? `Replying from Attune is not available for this message (${appDisplayName(n.app)} did not offer it, or Attune was restarted). Open the chat to reply.`
          : 'Could not send. Open the chat to reply.',
      );
    }
    void refreshNotifications();
  };

  return (
    <NotificationTile
      n={n}
      footer={
        <View style={{ gap: space[3] }}>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: space[2] }}>
            <SmallButton label="Open" icon={<ExternalLink size={14} color={c.text} strokeWidth={2} />} fg={c.text} bg={c.surface} onPress={onOpen} />
            {n.canReply && (
              <SmallButton label="Reply" icon={<Reply size={14} color={c.text} strokeWidth={2} />} fg={c.text} bg={c.surface} onPress={() => setReplying((v) => !v)} />
            )}
            {n.canMarkRead && (
              <SmallButton label="Mark read" icon={<CheckCheck size={14} color={c.text} strokeWidth={2} />} fg={c.text} bg={c.surface} onPress={onMarkRead} />
            )}
            <IconDeleteButton onPress={onDelete} />
          </View>
          {replying && (
            <View style={{ flexDirection: 'row', gap: space[2], alignItems: 'flex-end' }}>
              <TextInput
                value={draft}
                onChangeText={setDraft}
                autoFocus
                returnKeyType="send"
                onSubmitEditing={send}
                placeholder={`Reply in ${appDisplayName(n.app)}`}
                placeholderTextColor={c.textTertiary}
                multiline
                accessibilityLabel="Reply text"
                style={{
                  flex: 1,
                  minHeight: control.touchTarget,
                  maxHeight: space[11] + space[8],
                  paddingHorizontal: space[3],
                  paddingVertical: space[2],
                  borderRadius: radius.md,
                  backgroundColor: c.surface,
                  color: c.text,
                  fontSize: type.body.fontSize,
                }}
              />
              <PressableScale
                onPress={send}
                disabled={sending || !draft.trim()}
                accessibilityLabel="Send reply"
                style={{
                  width: control.touchTarget,
                  height: control.touchTarget,
                  borderRadius: radius.pill,
                  alignItems: 'center',
                  justifyContent: 'center',
                  backgroundColor: a.base,
                  opacity: sending || !draft.trim() ? 0.4 : 1,
                }}
              >
                <Send size={control.iconSmall} color={c.textInverse} strokeWidth={control.stroke} />
              </PressableScale>
            </View>
          )}
          {note && <Text variant="callout" color={a.text}>{note}</Text>}
        </View>
      }
    >
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }}>
        <SmallButton label="Important" icon={<Check size={14} color={a.text} strokeWidth={2} />} fg={a.text} bg={a.soft} onPress={() => onFeedback(true)} />
        <SmallButton label="Not important" icon={<X size={14} color={c.textSecondary} strokeWidth={2} />} fg={c.textSecondary} bg={c.surfaceRaised} onPress={() => onFeedback(false)} />
      </View>
      <WhyList n={n} />
    </NotificationTile>
  );
}

function CompactMessage({ n, note, onOpen, onImportant, onDelete }: { n: RankedNotification; note?: string; onOpen: () => void; onImportant: () => void; onDelete: () => void }) {
  const { c, feature } = useTheme();
  const a = feature('notify');
  return (
    <NotificationTile n={n}>
      {note && <Text variant="caption" color={a.text}>{note}</Text>}
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2], alignItems: 'center' }}>
        <SmallButton label="Open" fg={c.text} bg={c.surfaceRaised} onPress={onOpen} />
        <SmallButton label="Important" fg={a.text} bg={a.soft} onPress={onImportant} />
        <IconDeleteButton onPress={onDelete} />
      </View>
      <WhyList n={n} />
    </NotificationTile>
  );
}

function NotificationTile({
  n,
  subtitle,
  footer,
  children,
}: {
  n: RankedNotification;
  subtitle?: string;
  footer?: ReactNode;
  children?: ReactNode;
}) {
  const { c, feature } = useTheme();
  const accent = feature('notify');
  const [expanded, setExpanded] = useState(false);
  return (
    <Card raised padded={false}>
      <PressableScale
        accessibilityRole="button"
        accessibilityState={{ expanded }}
        onPress={() => setExpanded((value) => !value)}
        style={{ padding: space[4], gap: space[2], minHeight: control.touchTarget }}
      >
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: space[2] }}>
          <Bell size={control.iconSmall} color={accent.text} strokeWidth={control.stroke} />
          <Text variant="caption" tone="secondary" style={{ flex: 1, minWidth: 0 }}>
            {appDisplayName(n.app)} · {ago(n.postedAt)}
          </Text>
          <Text variant="numeral" tone="tertiary">
            {Math.round(n.score * 100)}
          </Text>
          <View style={{ transform: [{ rotate: expanded ? '180deg' : '0deg' }] }}>
            <ChevronDown size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />
          </View>
        </View>
        <Text variant="bodyMedium" numberOfLines={expanded ? undefined : 1}>{n.sender}</Text>
        {n.conversation && n.conversation !== n.sender && (
          <Text variant="caption" tone="secondary" numberOfLines={expanded ? undefined : 1}>{n.conversation}</Text>
        )}
        <Text variant="callout" numberOfLines={expanded ? undefined : 2}>
          {n.text || subtitle || 'Message preview unavailable'}
        </Text>
        {n.text && subtitle && <Text variant="caption" tone="secondary">{subtitle}</Text>}
      </PressableScale>
      {footer && (
        <View style={{ paddingHorizontal: space[4], paddingBottom: space[4] }}>
          {footer}
        </View>
      )}
      {expanded && children && (
        <View style={{ padding: space[4], gap: space[3], backgroundColor: c.surface, borderTopWidth: control.hairline, borderTopColor: c.border }}>
          {children}
        </View>
      )}
    </Card>
  );
}

/** Expandable, line-by-line explanation of the score, its confidence and uncertainty. */
function WhyList({ n }: { n: RankedNotification }) {
  const { c } = useTheme();
  const [open, setOpen] = useState(false);
  if (n.explanation.length === 0 && !n.uncertain && !n.meaning) return null;
  return (
    <View style={{ marginTop: space[1] }}>
      <PressableScale
        onPress={() => setOpen((v) => !v)}
        accessibilityLabel={open ? 'Hide why' : 'Why this ranking'}
        accessibilityState={{ expanded: open }}
        style={{ minHeight: control.touchTarget, justifyContent: 'center' }}
      >
        <Text variant="caption" tone="secondary">
          {open ? 'Hide why' : `Why ${Math.round(n.score * 100)}?`}
          {n.uncertain ? ' · Attune is unsure' : ''}
        </Text>
      </PressableScale>
      {open && (
        <View style={{ gap: space[1], padding: space[3], borderRadius: radius.md, backgroundColor: c.surfaceRaised }}>
          {n.meaning && (
            <Text variant="caption" tone="secondary">
              {n.meaning.source} · {formatIntent(n.meaning.intent)}
            </Text>
          )}
          {n.explanation.map((line) => (
            <WhyLine key={line.code} label={line.label} points={line.points} />
          ))}
          <Text variant="caption" tone="tertiary" style={{ marginTop: space[1] }}>
            Evidence strength {Math.round(n.confidence * 100)}%.
            {n.uncertain && n.verdict === 'original' ? ' The original stayed in place.' : ''}
          </Text>
        </View>
      )}
    </View>
  );
}

function WhyLine({ label, points }: { label: string; points: number }) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', justifyContent: 'space-between', gap: space[3] }}>
      <Text variant="caption" tone="secondary" style={{ flex: 1 }}>{label}</Text>
      <Text variant="caption" color={points === 0 ? c.textTertiary : points > 0 ? c.text : c.textSecondary}>
        {points > 0 ? `+${points}` : String(points)}
      </Text>
    </View>
  );
}

function PersonRow({ person, last }: { person: NotifyPerson; last: boolean }) {
  const { c, feature } = useTheme();
  const a = feature('notify');
  const native = getAttuneNative();
  const [expanded, setExpanded] = useState(false);

  const setTier = async (tier: SenderTier) => {
    if (!native) return;
    haptic.toggle();
    const saved = await native.setConversationTier(person.key, tier.toUpperCase()).catch(() => null);
    if (saved) setState((s) => ({ notifyPeople: s.notifyPeople.map((p) => p.key === person.key ? mapPerson(saved) : p) }));
    else Alert.alert('Could not save this tag', 'Try again.');
    void refreshNotifications();
  };
  const setRule = async (rule: ChatRule) => {
    if (!native) return;
    haptic.toggle();
    const saved = await native.setConversationRule(person.key, rule.toUpperCase()).catch(() => null);
    if (saved) setState((s) => ({ notifyPeople: s.notifyPeople.map((p) => p.key === person.key ? mapPerson(saved) : p) }));
    else Alert.alert('Could not save this chat rule', 'Try again.');
    void refreshNotifications();
  };
  const learned =
    person.learnedPoints >= 3
      ? `You usually open or reply (+${person.learnedPoints})`
      : person.learnedPoints <= -3
        ? `You usually skip it (${person.learnedPoints})`
        : person.responses > 0
          ? 'No clear pattern yet'
          : 'Nothing learned yet';

  const summaryParts = [
    person.kind === 'sender' ? 'Person' : 'Chat',
    person.app ? appDisplayName(person.app) : null,
    person.tier !== 'unknown' ? TIER_LABEL[person.tier] : null,
    person.rule !== 'auto' ? RULE_LABEL[person.rule] : null,
  ].filter(Boolean);

  return (
    <View
      style={{
        paddingVertical: space[3],
        borderBottomWidth: last ? 0 : control.hairline,
        borderBottomColor: c.border,
        gap: space[3],
      }}
    >
      <PressableScale
        accessibilityRole="button"
        accessibilityState={{ expanded }}
        onPress={() => setExpanded((v) => !v)}
        style={{ flexDirection: 'row', alignItems: 'center', gap: space[3], minHeight: control.touchTarget }}
      >
        <View style={{ flex: 1, minWidth: 0, gap: space[1] }}>
          <Text variant="bodyMedium" numberOfLines={1}>{person.name}</Text>
          <Text variant="caption" tone="tertiary" numberOfLines={1}>
            {summaryParts.join(' · ')}
          </Text>
          <Text variant="caption" tone="secondary" numberOfLines={1}>{learned}</Text>
        </View>
        <View style={{ transform: [{ rotate: expanded ? '180deg' : '0deg' }] }}>
          <ChevronDown size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />
        </View>
      </PressableScale>
      {expanded && (
        <View style={{ gap: space[3] }}>
          <View style={{ gap: space[1] }}>
            <Text variant="caption" tone="tertiary">Relationship</Text>
            <ChoiceRow
              options={(['family', 'close', 'class', 'work', 'unknown'] as SenderTier[]).map((t) => ({ value: t, label: TIER_LABEL[t] }))}
              value={person.tier}
              onChange={setTier}
              accent={a.text}
              soft={a.soft}
              border={c.border}
            />
          </View>
          <View style={{ gap: space[1] }}>
            <Text variant="caption" tone="tertiary">Routing rule</Text>
            <ChoiceRow
              options={(['auto', 'always_priority', 'quiet'] as ChatRule[]).map((r) => ({ value: r, label: RULE_LABEL[r] }))}
              value={person.rule}
              onChange={setRule}
              accent={a.text}
              soft={a.soft}
              border={c.border}
            />
          </View>
        </View>
      )}
    </View>
  );
}

function ChoiceRow<T extends string>({
  options,
  value,
  onChange,
  accent,
  soft,
  border,
}: {
  options: { value: T; label: string }[];
  value: T;
  onChange: (value: T) => void;
  accent: string;
  soft: string;
  border: string;
}) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2] }} accessibilityRole="radiogroup">
      {options.map((option) => {
        const selected = option.value === value;
        return (
          <PressableScale
            key={option.value}
            onPress={() => onChange(option.value)}
            accessibilityRole="radio"
            accessibilityState={{ selected }}
            accessibilityLabel={option.label}
            style={{
              paddingHorizontal: space[4],
              minHeight: control.touchTarget,
              justifyContent: 'center',
              borderRadius: radius.pill,
              backgroundColor: selected ? soft : 'transparent',
              borderWidth: control.hairline,
              borderColor: selected ? soft : border,
            }}
          >
            <Text variant="caption" color={selected ? accent : c.textSecondary}>{option.label}</Text>
          </PressableScale>
        );
      })}
    </View>
  );
}

function IconDeleteButton({ onPress }: { onPress: () => void }) {
  const { c } = useTheme();
  return (
    <PressableScale
      onPress={onPress}
      accessibilityLabel="Delete from Attune"
      style={{ width: control.touchTarget, height: control.touchTarget, alignItems: 'center', justifyContent: 'center' }}
    >
      <Trash size={control.iconSmall} color={c.textTertiary} strokeWidth={control.stroke} />
    </PressableScale>
  );
}

function SmallButton({ label, icon, onPress, fg, bg }: { label: string; icon?: ReactNode; onPress: () => void; fg: string; bg: string }) {
  return (
    <PressableScale
      onPress={onPress}
      haptics={false}
      accessibilityLabel={label}
      style={{ flexDirection: 'row', alignItems: 'center', gap: space[2], minHeight: control.touchTarget, paddingHorizontal: space[4], borderRadius: radius.pill, backgroundColor: bg }}
    >
      {icon}
      <Text variant="calloutMedium" color={fg} style={{ flexShrink: 1 }}>
        {label}
      </Text>
    </PressableScale>
  );
}
