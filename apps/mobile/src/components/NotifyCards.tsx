import { useState, type ReactNode } from 'react';
import { Alert, TextInput, View } from 'react-native';
import { Bell, Check, CheckCheck, ChevronDown, ExternalLink, Reply, Send, Trash, TriangleAlert, X } from 'lucide-react-native';
import { control, radius, space, type, useTheme } from '@/theme';
import { Card, PressableScale, Text } from '@/ui';
import { getAttuneNative } from '../../modules/attune-native';
import { refreshNotifications } from '@/state/nativeHydration';
import { HEALTH_ISSUES, mapPerson } from '@/state/notifyMapping';
import { requestPostNotifications } from '@/state/permissionInfo';
import { setState } from '@/state/store';
import { ago } from '@/lib/format';
import { appDisplayName } from '@/lib/appDisplayName';
import { haptic } from '@/lib/haptics';
import type { ChatRule, NotifyPerson, RankedNotification, SenderTier } from '@/state/types';

export const TIER_LABEL: Record<SenderTier, string> = { family: 'Family', close: 'Close', class: 'Class', work: 'Work', unknown: 'None' };
export const RULE_LABEL: Record<ChatRule, string> = { auto: 'Auto', always_priority: 'Always priority', quiet: 'Quiet' };

function formatIntent(intent: string): string {
  const trimmed = intent.trim();
  if (!trimmed) return 'Uncertain';
  return trimmed.charAt(0).toUpperCase() + trimmed.slice(1);
}

/** Shows missing Priority Inbox permissions/settings with direct Android repair shortcuts. */
export function NotifyHealthCard({ issues, lastEventAt }: { issues: string[]; lastEventAt: number | null }) {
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
              <NotifySmallButton label="Fix in settings" fg={c.text} bg={c.surfaceRaised} onPress={() => fix(issue)} />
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

/** Renders an elevated priority notification with Open, inline Reply, Mark read, and feedback. */
export function NotifyPriorityCard({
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
    <NotifyTile
      n={n}
      footer={
        <View style={{ gap: space[3] }}>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: space[2] }}>
            <NotifySmallButton label="Open" icon={<ExternalLink size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />} fg={c.text} bg={c.surface} onPress={onOpen} haptics={false} />
            {n.canReply && (
              <NotifySmallButton label="Reply" icon={<Reply size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />} fg={c.text} bg={c.surface} onPress={() => setReplying((v) => !v)} />
            )}
            {n.canMarkRead && (
              <NotifySmallButton label="Mark read" icon={<CheckCheck size={control.iconSmall} color={c.text} strokeWidth={control.stroke} />} fg={c.text} bg={c.surface} onPress={onMarkRead} haptics={false} />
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
        <NotifySmallButton label="Important" icon={<Check size={control.iconSmall} color={a.text} strokeWidth={control.stroke} />} fg={a.text} bg={a.soft} onPress={() => onFeedback(true)} haptics={false} />
        <NotifySmallButton label="Not important" icon={<X size={control.iconSmall} color={c.textSecondary} strokeWidth={control.stroke} />} fg={c.textSecondary} bg={c.surfaceRaised} onPress={() => onFeedback(false)} haptics={false} />
      </View>
      <NotifyWhyList n={n} />
    </NotifyTile>
  );
}

/** Compact card for held digest entries inside an expanded app group. */
export function NotifyHeldCard({ n, note, onOpen, onImportant, onDelete }: { n: RankedNotification; note?: string; onOpen: () => void; onImportant: () => void; onDelete: () => void }) {
  const { c, feature } = useTheme();
  const a = feature('notify');
  return (
    <NotifyTile n={n}>
      {note && <Text variant="caption" color={a.text}>{note}</Text>}
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space[2], alignItems: 'center' }}>
        <NotifySmallButton label="Open" fg={c.text} bg={c.surfaceRaised} onPress={onOpen} haptics={false} />
        <NotifySmallButton label="Important" fg={a.text} bg={a.soft} onPress={onImportant} haptics={false} />
        <IconDeleteButton onPress={onDelete} />
      </View>
      <NotifyWhyList n={n} />
    </NotifyTile>
  );
}

/** Collapsible notification tile showing app, timestamp, score numeral, and message summary. */
export function NotifyTile({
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
export function NotifyWhyList({ n }: { n: RankedNotification }) {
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

/** Expandable sender/conversation row letting users assign explicit relationship tags or routing rules. */
export function NotifyPersonRow({ person, last = false }: { person: NotifyPerson; last?: boolean }) {
  const { c, feature } = useTheme();
  const a = feature('notify');
  const native = getAttuneNative();
  const [expanded, setExpanded] = useState(false);

  const updatePerson = async (
    apply: () => Promise<Parameters<typeof mapPerson>[0] | null>,
    failureTitle: string,
  ) => {
    if (!native) return;
    haptic.toggle();
    const saved = await apply().catch(() => null);
    if (saved) setState((s) => ({ notifyPeople: s.notifyPeople.map((p) => (p.key === person.key ? mapPerson(saved) : p)) }));
    else Alert.alert(failureTitle, 'Try again.');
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
            <NotifyChoiceRow
              options={(['family', 'close', 'class', 'work', 'unknown'] as SenderTier[]).map((t) => ({ value: t, label: TIER_LABEL[t] }))}
              value={person.tier}
              onChange={(tier) =>
                updatePerson(() => native!.setConversationTier(person.key, tier.toUpperCase()), 'Could not save this tag')
              }
              accent={a.text}
              soft={a.soft}
              border={c.border}
            />
          </View>
          <View style={{ gap: space[1] }}>
            <Text variant="caption" tone="tertiary">Routing rule</Text>
            <NotifyChoiceRow
              options={(['auto', 'always_priority', 'quiet'] as ChatRule[]).map((r) => ({ value: r, label: RULE_LABEL[r] }))}
              value={person.rule}
              onChange={(rule) =>
                updatePerson(() => native!.setConversationRule(person.key, rule.toUpperCase()), 'Could not save this chat rule')
              }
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

/** Tokenized pill radio group used across filter bars and per-chat rules. */
export function NotifyChoiceRow<T extends string>({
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

/** Pill action button adhering to touch target and design token spacing. */
export function NotifySmallButton({
  label,
  icon,
  onPress,
  fg,
  bg,
  haptics = 'tap',
}: {
  label: string;
  icon?: ReactNode;
  onPress: () => void;
  fg: string;
  bg: string;
  haptics?: 'tap' | 'press' | 'toggle' | false;
}) {
  return (
    <PressableScale
      onPress={onPress}
      haptics={haptics}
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
