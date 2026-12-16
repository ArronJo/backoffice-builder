'use client';
/*
 * 상태 · 안내 부품 — UI Pattern Atlas 패턴(status-dot · tag · badge · alert-banner · callout · empty-state · spinner · skeleton · progress-bar · kbd · avatar)의
 * 구조와 클래스를 옮기고, 색은 사이트 토큰(ink · graphite · rule · field · positive · negative · marker)으로 바꿨다 (다크 테마를 따르게).
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * 더한 토큰: warning(주의 글자 · 점) — atlas.css 의 --color-warning
 */
import { CheckmarkCircle20Filled, Dismiss16Regular, DocumentSearch20Regular, ErrorCircle20Filled, Info20Filled, Warning20Filled } from '@fluentui/react-icons';
import type { HTMLAttributes, ReactNode } from 'react';
import { cx } from './cx';

/* ───────── 돌아가는 표시 · 자리 표시 · 진행 막대 ───────── */

/**
 * 돌아가는 표시 — [label] 이 화면 낭독기에 읽힌다(기본 '불러오는 중입니다'). null 이면 꾸밈으로만 쓴다(버튼 안 등).
 * 글자와 함께 보이려면 children 을 준다
 */
export function Spinner({
  size = 'md',
  label = '불러오는 중입니다',
  children,
  className,
}: {
  size?: 'sm' | 'md' | 'lg';
  label?: string | null;
  children?: ReactNode;
  className?: string;
}) {
  const box = size === 'sm' ? 'size-4 border-2' : size === 'lg' ? 'size-8 border-[3px]' : 'size-5 border-2';
  const ring = <span aria-hidden="true" className={cx('inline-block shrink-0 animate-spin rounded-full border-current border-r-transparent motion-reduce:animate-none', box)} />;
  if (label === null && !children) return ring;
  return (
    <span role="status" className={cx('inline-flex items-center gap-2 text-caption text-graphite', className)}>
      {ring}
      {children ?? <span className="sr-only">{label}</span>}
    </span>
  );
}

/** 자리 표시 — 내용이 오기 전 모양만 보인다. 크기는 className 으로 (예: 'h-4 w-40') */
export function Skeleton({ className }: { className?: string }) {
  return <span aria-hidden="true" className={cx('block animate-pulse rounded-control bg-field motion-reduce:animate-none', className)} />;
}

/** 진행 막대 — [value] 0 ~ 100. 없으면 끝을 모르는 진행(왕복 막대). [label] 은 화면 낭독기 이름 */
export function ProgressBar({ value, label, className }: { value?: number; label: string; className?: string }) {
  const v = value === undefined ? undefined : Math.max(0, Math.min(100, value));
  return (
    <div
      role="progressbar"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={v}
      className={cx('relative h-1.5 w-full overflow-hidden rounded-full bg-field', className)}
    >
      {v === undefined ? (
        <span className="absolute inset-y-0 left-0 w-1/3 animate-pulse rounded-full bg-ink motion-reduce:animate-none" />
      ) : (
        <span className="block h-full rounded-full bg-ink transition-[width] motion-reduce:transition-none" style={{ width: `${v}%` }} />
      )}
    </div>
  );
}

/* ───────── 꼬리표 · 숫자 배지 · 상태 점 ───────── */

export type TagTone = 'neutral' | 'outline' | 'marker' | 'positive' | 'negative' | 'warning';
const TAG_TONE = new Map<TagTone, string>([
  ['neutral', 'bg-field text-ink'],
  ['outline', 'border border-rule text-graphite'],
  ['marker', 'bg-marker text-marker-ink'],
  ['positive', 'bg-positive/10 text-positive'],
  ['negative', 'bg-negative/10 text-negative'],
  ['warning', 'bg-warning/10 text-warning'],
]);

/** 꼬리표 — 짧은 분류 · 값. [onRemove] 를 주면 오른쪽에 지우기 버튼([removeLabel] 은 '○○ 지우기') */
export function Tag({
  tone = 'neutral',
  children,
  onRemove,
  removeLabel,
  className,
}: {
  tone?: TagTone;
  children: ReactNode;
  onRemove?: () => void;
  removeLabel?: string;
  className?: string;
}) {
  return (
    <span className={cx('inline-flex h-6 max-w-full items-center gap-1 rounded-tag px-2 text-micro font-medium whitespace-nowrap', TAG_TONE.get(tone), className)}>
      <span className="truncate">{children}</span>
      {onRemove && (
        <button
          type="button"
          onClick={onRemove}
          aria-label={removeLabel ?? '지우기'}
          title={removeLabel ?? '지우기'}
          className="-mr-1 grid size-4 place-items-center rounded-tag hover:bg-ink/10"
        >
          <Dismiss16Regular aria-hidden="true" className="size-3" />
        </button>
      )}
    </span>
  );
}

/** 숫자 배지 — 읽지 않은 수 등. [max] 를 넘으면 'max+' */
export function Badge({ count, max = 99, label, className }: { count: number; max?: number; label?: string; className?: string }) {
  if (count <= 0) return null;
  return (
    <span
      aria-label={label}
      className={cx('inline-grid h-5 min-w-5 place-items-center rounded-full bg-negative px-1.5 text-micro leading-none font-semibold text-paper tabular-nums', className)}
    >
      {count > max ? `${max}+` : count}
    </span>
  );
}

export type StatusTone = 'positive' | 'negative' | 'warning' | 'neutral' | 'ink';
const DOT_TONE = new Map<StatusTone, string>([
  ['positive', 'bg-positive'],
  ['negative', 'bg-negative ring-4 ring-negative/20'],
  ['warning', 'bg-warning'],
  ['neutral', 'bg-subtle'],
  ['ink', 'bg-ink'],
]);

/**
 * 상태 점 — 작은 점 + 글자. 뜻은 글자가 전한다(색만으로 뜻을 전하지 않는다).
 * 위험(negative)은 점 둘레에 옅은 고리를 둘러 한 번 더 눈에 띄게 한다
 */
export function StatusDot({ tone, children, className }: { tone: StatusTone; children: ReactNode; className?: string }) {
  return (
    <span className={cx('inline-flex items-center gap-1.5 text-caption font-medium whitespace-nowrap text-ink', className)}>
      <span aria-hidden="true" className={cx('size-2 shrink-0 rounded-full', DOT_TONE.get(tone))} />
      {children}
    </span>
  );
}

/* ───────── 알림 띠 · 덧붙임 상자 ───────── */

export type AlertTone = 'info' | 'success' | 'warning' | 'error';
type AlertLook = { box: string; icon: string; Icon: typeof Info20Filled };
const ALERT_INFO: AlertLook = { box: 'border-rule bg-field', icon: 'text-graphite', Icon: Info20Filled };
const ALERT_TONE = new Map<AlertTone, AlertLook>([
  ['info', ALERT_INFO],
  ['success', { box: 'border-positive/30 bg-positive/10', icon: 'text-positive', Icon: CheckmarkCircle20Filled }],
  ['warning', { box: 'border-warning/40 bg-warning/10', icon: 'text-warning', Icon: Warning20Filled }],
  ['error', { box: 'border-negative/30 bg-negative/10', icon: 'text-negative', Icon: ErrorCircle20Filled }],
]);

/**
 * 알림 띠 — 사람이 처리하거나 닫을 때까지 남는 안내. 오류는 바로 읽히고(role=alert) 나머지는 차례가 오면 읽힌다(role=status).
 * [onClose] 를 주면 오른쪽 위 닫기 버튼. [title] 없이 children 만 줘도 된다
 */
export function AlertBanner({
  tone = 'info',
  title,
  children,
  action,
  onClose,
  className,
  ...rest
}: Omit<HTMLAttributes<HTMLDivElement>, 'title'> & { tone?: AlertTone; title?: ReactNode; children?: ReactNode; action?: ReactNode; onClose?: () => void }) {
  const t = ALERT_TONE.get(tone) ?? ALERT_INFO;
  return (
    <div role={tone === 'error' ? 'alert' : 'status'} className={cx('flex items-start gap-3 rounded-surface border px-4 py-3 text-caption text-ink', t.box, className)} {...rest}>
      <t.Icon aria-hidden="true" className={cx('mt-px size-5 shrink-0', t.icon)} />
      <div className="min-w-0 flex-1">
        {title && <p className="font-semibold">{title}</p>}
        {children && <div className={cx(title ? 'mt-1' : undefined, 'leading-6')}>{children}</div>}
        {action && <div className="mt-3">{action}</div>}
      </div>
      {onClose && (
        <button
          type="button"
          onClick={onClose}
          aria-label="닫기"
          title="닫기"
          className="-m-1 grid size-8 shrink-0 place-items-center rounded-control text-graphite hover:bg-ink/5 hover:text-ink"
        >
          <Dismiss16Regular aria-hidden="true" />
        </button>
      )}
    </div>
  );
}

export type CalloutTone = 'note' | 'tip' | 'warning';
const CALLOUT = new Map<CalloutTone, { label: string; tone: AlertTone }>([
  ['note', { label: '참고', tone: 'info' }],
  ['tip', { label: '도움말', tone: 'success' }],
  ['warning', { label: '주의', tone: 'warning' }],
]);

/** 덧붙임 상자 — 본문 흐름 안의 참고 · 도움말 · 주의(role=note). 제목이 없으면 종류 이름을 제목으로 — 색만으로 뜻을 전하지 않는다 */
export function Callout({ tone = 'note', title, children, className }: { tone?: CalloutTone; title?: ReactNode; children: ReactNode; className?: string }) {
  const c = CALLOUT.get(tone);
  const t = ALERT_TONE.get(c?.tone ?? 'info') ?? ALERT_INFO;
  return (
    <aside role="note" className={cx('flex gap-3 rounded-surface border px-4 py-3 text-caption text-ink', t.box, className)}>
      <t.Icon aria-hidden="true" className={cx('mt-px size-5 shrink-0', t.icon)} />
      <div className="min-w-0">
        <p className="font-semibold">{title ?? c?.label}</p>
        <div className="mt-0.5 leading-6">{children}</div>
      </div>
    </aside>
  );
}

/* ───────── 빈 화면 ───────── */

/**
 * 빈 화면 — 둥근 아이콘 · 굵은 한 줄 · 다음에 할 일 · (있으면) 버튼.
 * [inline] 은 표 · 판 안에 넣을 때 — 점선 테두리 없이 가운데만 맞춘다
 */
export function EmptyState({ title, description, action, inline, icon }: { title: string; description?: ReactNode; action?: ReactNode; inline?: boolean; icon?: ReactNode }) {
  return (
    <div role="status" className={cx('flex flex-col items-center px-6 py-10 text-center', !inline && 'rounded-surface border border-dashed border-rule-strong')}>
      <span aria-hidden="true" className="mb-4 grid size-12 place-items-center rounded-full bg-field text-subtle">
        {icon ?? <DocumentSearch20Regular />}
      </span>
      <p className="text-body font-semibold text-ink">{title}</p>
      {description && <p className="mt-1.5 max-w-xs text-caption text-graphite">{description}</p>}
      {action && <div className="mt-5">{action}</div>}
    </div>
  );
}

/* ───────── 키 · 아바타 ───────── */

/** 키보드 안내 — 틀 글꼴(sans) · micro */
export function Kbd({ children }: { children: ReactNode }) {
  return <kbd className="rounded-tag border border-rule px-1.5 font-sans text-micro text-graphite">{children}</kbd>;
}

/** 아바타 — 이름 첫 글자. [src] 가 있으면 그림(같은 출처 주소 · data: 만) */
export function Avatar({ name, src, size = 'md', className }: { name: string; src?: string | null; size?: 'sm' | 'md' | 'lg'; className?: string }) {
  const cls = cx(
    'inline-grid shrink-0 place-items-center overflow-hidden rounded-full bg-field font-medium text-graphite',
    size === 'sm' ? 'size-6 text-micro' : size === 'lg' ? 'size-10 text-body-sm' : 'size-8 text-caption',
    className,
  );
  if (src)
    return (
      <span className={cls}>
        <img src={src} alt={name} className="size-full object-cover" />
      </span>
    );
  return (
    <span className={cls} role="img" aria-label={name}>
      <span aria-hidden="true">{Array.from(name.trim())[0] ?? '?'}</span>
    </span>
  );
}
