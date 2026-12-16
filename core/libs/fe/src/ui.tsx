'use client';
// 화면 공통 부품 — UI Pattern Atlas 사이트 디자인(Tailwind CSS 4 + 사이트 토큰, styles/atlas.css) 위의 부품(ui/*)을 모아 내보낸다.
// 화면은 './ui' 에서 가져온다. 아래 이름(Notice · Popup · Pager · SortTh …)은 예전 이름 그대로 두고 새 부품으로 다시 지었다 — 옮기는 법은 ui/MIGRATION.md
import { useId, useState, type ReactNode } from 'react';
import { PAGE_SIZES, type PageSize } from './api';
import { formatTime } from './labels';
import { AlertBanner, StatusDot, type StatusTone } from './ui/feedback';
import { PasswordField, Select } from './ui/field';
import { Modal } from './ui/overlay';
import { Pagination, SortHeader } from './ui/table';
import { cx } from './ui/cx';
import classes from './ui.module.css';

export { Button, buttonClassName, IconButton, LinkButton, navLinkClassName, TextLink, textLinkClassName, type ButtonSize, type ButtonVariant } from './ui/button';
export { Checkbox, CheckboxGroup, RadioGroup, SegmentedControl, Switch, type ChoiceOption, type SegmentOption } from './ui/choice';
export { cx } from './ui/cx';
export {
  AlertBanner,
  Avatar,
  Badge,
  Callout,
  EmptyState,
  Kbd,
  ProgressBar,
  Skeleton,
  Spinner,
  StatusDot,
  Tag,
  type AlertTone,
  type CalloutTone,
  type StatusTone,
  type TagTone,
} from './ui/feedback';
export {
  DateTimeInput,
  Field,
  inputClassName,
  PasswordField,
  SearchField,
  Select,
  TagInput,
  Textarea,
  TextField,
  useFieldIds,
  type FieldProps,
  type FieldSize,
  type SelectOption,
} from './ui/field';
export { Card, DescriptionList, Divider, Page, PageTitle, Section, SectionTitle, Toolbar } from './ui/layout';
export { ConfirmDialog, DropdownMenu, Modal, Popover, Tooltip, useEscapeLayer, usePopupRules, type MenuItem, type ModalProps, type TriggerProps } from './ui/overlay';
export { EmptyRow, getPageItems, Pagination, SortHeader, Table, TableWrap, Td, Th } from './ui/table';
export { Tabs, type TabItem } from './ui/tabs';
export { ThemeBridge, ThemeToggle, useTheme, type ResolvedTheme, type ThemePreference } from './ui/theme';

/** 예전 공통 클래스(ui.module.css) — 절(section) · 표 틀(tableWrap) · 찾기 줄(toolbar) 등. 새 화면은 Page · Section · TableWrap · Toolbar 부품을 쓴다 */
export function useStyles() {
  return classes;
}

type Tone = 'success' | 'danger' | 'warning' | 'informative' | 'brand';
const TONE = new Map<Tone, StatusTone>([
  ['success', 'positive'],
  ['danger', 'negative'],
  ['warning', 'warning'],
  ['informative', 'neutral'],
  ['brand', 'ink'],
]);

/**
 * 상태 표시 — Atlas Status Dot: 작은 점 + 글자. 색은 성공 · 위험 · 주의 · 중립 넷뿐이고, 뜻은 글자가 전한다 (색만으로 뜻을 전하지 않는다).
 * 위험은 점 둘레에 옅은 고리를 둘러 한 번 더 눈에 띄게 한다. 새 화면은 StatusDot 을 바로 써도 된다
 */
export function StatusBadge({ tone, children }: { tone: Tone; children: ReactNode }) {
  return <StatusDot tone={TONE.get(tone) ?? 'neutral'}>{children}</StatusDot>;
}

/** 출처 표기 — 외부 자료를 쓴 곳에 둔다. 왼쪽 막대가 있는 인용 상자로, 바탕 글과 섞이지 않게. [title] 은 무엇의 출처인지 */
export function SourceNote({ title, children }: { title: string; children: ReactNode }) {
  return (
    <aside
      aria-label={`출처 — ${title}`}
      className="flex flex-wrap items-center gap-x-3 gap-y-1 rounded-control border border-l-4 border-rule border-l-rule-strong bg-paper px-4 py-3 text-caption text-graphite [&_cite]:not-italic"
    >
      <span className="rounded-full bg-field px-2 py-px text-micro font-semibold text-graphite">출처</span>
      <span className="font-semibold text-ink">{title}</span>
      <span>{children}</span>
    </aside>
  );
}

export type NoticeValue = { intent: 'success' | 'error' | 'warning' | 'info'; text: string } | null;

/**
 * 안내 · 오류 문구 — 오류는 바로 읽히게(role=alert), 나머지는 차례가 오면 읽힌다(role=status).
 * 오류는 화면 위(머리글 바로 아래)에 붙어 내려도 보이고, X 로 닫는다. 새 문구가 오면 다시 보인다 (docs/16. 화면.md §1-31)
 */
export function Notice({ value }: { value: NoticeValue }) {
  // 닫은 문구 — 부모가 새 문구(새 객체)를 주면 다시 보인다
  const [closed, setClosed] = useState<NoticeValue>(null);
  if (!value || closed === value) return null;
  const error = value.intent === 'error';
  return (
    <AlertBanner tone={value.intent} onClose={error ? () => setClosed(value) : undefined} className={error ? 'sticky top-16 z-10 shadow-overlay in-[dialog]:top-0' : undefined}>
      {value.text}
    </AlertBanner>
  );
}

/** 페이지 나누기 — 쪽 번호 · 총 건수 · 한 페이지 건수(10 · 25 · 50건, 기본 10) (docs/16. 화면.md §3-1) */
export function Pager({ page, size, total, onChange, label }: { page: number; size: PageSize; total: number; onChange: (page: number, size: PageSize) => void; label: string }) {
  const last = Math.max(1, Math.ceil(total / Number(size)));
  const sizeId = useId();
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
      <Pagination page={page} pageCount={last} onChange={(p) => onChange(p, size)} label={`${label} 페이지`} />
      <p aria-live="polite" className="text-caption text-graphite tabular-nums">
        {page} / {last} 페이지 · 총 {total}건
      </p>
      <span className="grow" />
      <div className="flex items-center gap-2">
        <label htmlFor={sizeId} className="text-caption whitespace-nowrap text-graphite">
          한 페이지 건수
        </label>
        <Select
          id={sizeId}
          size="sm"
          value={size}
          onChange={(e) => onChange(1, e.currentTarget.value as PageSize)}
          data={PAGE_SIZES.map((n) => ({ value: n, label: `${n}건` }))}
          className="w-24"
        />
      </div>
    </div>
  );
}

/** 표 정렬 — 칸 이름과 방향. key 가 빈 문자열이면 서버의 기본 순서 */
export type Sort = { key: string; dir: 'asc' | 'desc' };
export const NO_SORT: Sort = { key: '', dir: 'asc' };

/** 같은 칸을 클릭할 때마다 오름차순 → 내림차순 → 해제(서버의 기본 순서). 다른 칸이면 오름차순부터 — 처음 정렬이 걸린 칸도 같다 */
export function nextSort(now: Sort, key: string): Sort {
  if (now.key !== key) return { key, dir: 'asc' };
  return now.dir === 'asc' ? { key, dir: 'desc' } : NO_SORT;
}

/**
 * 정렬되는 칸 머리글 — 클릭하시면 [onSort] 로 다음 정렬을 알린다 (docs/16. 화면.md §3-2).
 * 정렬은 서버가 걸러 낸 전체에서 한다 — 쪽마다 따로 정렬하면 순서가 틀리다. 화면 낭독기에는 aria-sort 로 알린다
 */
export function SortTh({ label, sortKey, sort, onSort }: { label: string; sortKey: string; sort: Sort; onSort: (next: Sort) => void }) {
  const on = sort.key === sortKey;
  return (
    <SortHeader
      label={label}
      dir={on ? sort.dir : null}
      onClick={() => onSort(nextSort(sort, sortKey))}
      title={
        on
          ? `${label} ${sort.dir === 'asc' ? '오름차순' : '내림차순'} — 클릭하시면 ${sort.dir === 'asc' ? '내림차순' : '정렬 해제'}`
          : `클릭하시면 ${label} 오름차순으로 정렬합니다`
      }
    />
  );
}

/** 로그인 흔적 한 번 — 서버 UsersController.Login 과 같은 모양 */
export type LoginTrace = { at: string; ip: string | null; browser: string | null; os: string | null; country: string | null };

/**
 * 로그인 흔적 — 첫 줄 시각, 둘째 줄 IP · 브라우저 / OS · 나라(graphite · 1px 작게). 사용자 관리 · 내 정보가 함께 쓴다.
 * [inline] 이면 한 줄로 `시각 - IP · 브라우저 / OS · 나라` (대시보드 내 정보, docs/16. 화면.md §2-9)
 */
export function LoginWhen({ l, extra, inline }: { l: LoginTrace | null | undefined; extra?: ReactNode; inline?: boolean }) {
  if (!l) return <>-</>;
  const rest = [l.ip, [l.browser, l.os].filter(Boolean).join(' / '), l.country].filter((v) => v && v !== '').join(' · ');
  if (inline) {
    return (
      <span>
        {formatTime(l.at)}
        {rest ? <span className="text-graphite"> - {rest}</span> : null}
        {extra}
      </span>
    );
  }
  return (
    <>
      <div>
        {formatTime(l.at)}
        {extra}
      </div>
      {rest ? <div className="mt-0.5 text-[calc(1em-1px)] text-graphite">{rest}</div> : null}
    </>
  );
}

/**
 * 팝업 틀 — 모든 팝업이 이것 하나를 쓴다 (사용자 지정 팝업 규칙). 새 화면은 Modal 을 바로 써도 된다(open · dismissible).
 * 안내 팝업: 우측 상단 닫기(aria-label "닫기") · Esc 로 닫힌다 · 배경을 클릭해도 닫히지 않는다 · 배경 딤 · 뒤 화면 스크롤 잠금.
 * 진행 팝업([progress]): 닫기 버튼 · Esc · 배경 클릭 모두 없다 — 작업이 끝나면 저절로 사라진다 (docs/16. 화면.md §1-23).
 * [actions] 는 아래 오른쪽 버튼 줄.
 */
export function Popup({
  opened,
  title,
  onClose,
  progress,
  size,
  actions,
  blur,
  children,
}: {
  opened: boolean;
  title: ReactNode;
  onClose?: () => void;
  progress?: boolean;
  size?: string | number;
  actions?: ReactNode;
  /** 뒤 화면을 흐리게(px) — 화면 내용보다 팝업에 먼저 눈이 가야 할 때 */
  blur?: number;
  children: ReactNode;
}) {
  return (
    <Modal open={opened} title={title} onClose={onClose} dismissible={!progress} size={size ?? 'md'} actions={actions} blur={blur}>
      {children}
    </Modal>
  );
}

/** 입력 두 칸이 같은가 — "비밀번호 확인" 안내용. 판정은 서버가 다시 한다 */
export function sameInput(a: string, b: string): boolean {
  return a === b;
}

/** 비밀번호 규칙 항목 (docs/04. 비밀번호.md §1) — 안내용이다. 판정은 서버가 한 곳의 규칙으로 한다 (docs/16. 화면.md §4-3) */
export function passwordRuleChecks(pw: string): { label: string; ok: boolean }[] {
  return [
    { label: '8자 이상 64자 이하', ok: pw.length >= 8 && pw.length <= 64 },
    { label: '영소문자', ok: /[a-z]/.test(pw) },
    { label: '영대문자', ok: /[A-Z]/.test(pw) },
    { label: '숫자', ok: /[0-9]/.test(pw) },
    { label: '특수문자', ok: /[!-/:-@[-`{-~]/.test(pw) },
    { label: '공백 없음', ok: pw.length > 0 && !/\s/.test(pw) },
  ];
}

/** 새 비밀번호를 입력하는 동안 규칙을 항목별로 ✓ 표시한다 (docs/16. 화면.md §4-3) */
export function PasswordRuleGuide({ value, id }: { value: string; id: string }) {
  return (
    <div id={id}>
      <p className="text-micro text-graphite">비밀번호 규칙 (안내용 — 최종 판정은 서버가 합니다. 최근에 쓴 비밀번호인지는 보낸 뒤에 알려 드립니다)</p>
      <ul className="mt-1 flex flex-wrap gap-1">
        {passwordRuleChecks(value).map((r) => (
          <li
            key={r.label}
            className={cx('rounded-full border px-2 py-0.5 text-micro', r.ok ? 'border-positive/40 bg-positive/10 text-positive' : 'border-rule bg-field text-ink')}
          >
            <span aria-hidden="true">{r.ok ? '✓ ' : '· '}</span>
            {r.label}
            <span className="sr-only">{r.ok ? ' — 충족' : ' — 아직 충족하지 않음'}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}

/**
 * 비밀번호 칸 — 예전 이름. PasswordField 와 같다(보기 버튼 · 제출 · 비우면 다시 가림).
 * [inputWrapperOrder] 는 Mantine 시절 속성 — 'description' 이 'input' 뒤에 있으면 설명을 칸 아래에 둔다(지금 기본도 아래)
 */
export function PasswordInput({ inputWrapperOrder, ...rest }: Parameters<typeof PasswordField>[0] & { inputWrapperOrder?: readonly string[] }) {
  const below = !inputWrapperOrder || inputWrapperOrder.indexOf('description') > inputWrapperOrder.indexOf('input');
  return <PasswordField descriptionPosition={rest.descriptionPosition ?? (below ? 'below' : 'above')} {...rest} />;
}

/** 내 접속 IP — 접근 IP 관리 · 차단 IP 관리 머리에 둔다. 인용처럼 왼쪽 띠와 옅은 바탕 */
export function MyIp({ ip, note }: { ip: string; note?: string }) {
  return (
    <div
      role="note"
      aria-label="내 접속 IP"
      className="flex flex-wrap items-baseline gap-x-3 gap-y-1 rounded-control border border-l-4 border-rule border-l-ink bg-field px-4 py-3"
    >
      <span className="text-caption text-graphite">내 접속 IP</span>
      <span className="font-mono text-body-sm font-semibold text-ink">{ip}</span>
      {note && <span className="text-caption text-graphite">{note}</span>}
    </div>
  );
}
