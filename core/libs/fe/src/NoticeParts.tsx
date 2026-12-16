'use client';
// 공지 화면 공통 부품 — 상태 표시 · 공문 머리 · 입력 구역 (docs/22. 공지사항.md §3-12).
// Atlas 모양: 상태는 StatusDot(점 + 글자), 머리는 상세 페이지처럼 제목 · graphite caption 메타 · rule 선, 입력 구역은 Section 판
import { useId, type ReactNode } from 'react';
import { Section, StatusDot, type StatusTone } from './ui';

export type MarkTone = 'live' | 'wait' | 'off' | 'alert' | 'danger';

const TONE = new Map<MarkTone, StatusTone>([
  ['live', 'positive'],
  ['wait', 'ink'],
  ['off', 'neutral'],
  ['alert', 'warning'],
  ['danger', 'negative'],
]);

/** 상태 — 점 하나와 글자. 색만으로 뜻을 전하지 않게 글자를 함께 둔다 */
export function StateMark({ tone, children }: { tone: MarkTone; children: ReactNode }) {
  return <StatusDot tone={TONE.get(tone) ?? 'neutral'}>{children}</StatusDot>;
}

/**
 * 공문 머리 — 상태 · 문서번호(caption graphite) · 제목(title 28 · 500) · 항목 목록(rule 위아래 선, 이름 graphite · 값 ink).
 * Atlas 패턴 상세 페이지의 머리(제목 → 메타 dl divide-y border-y)를 따른다
 */
export function DocHead({ mark, number, title, facts }: { mark: ReactNode; number: string; title: string; facts: { label: string; value: ReactNode }[] }) {
  return (
    <header className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
        {mark}
        <span className="text-caption text-graphite tabular-nums">{number}</span>
      </div>
      <h2 className="text-title font-medium [overflow-wrap:anywhere] text-ink">{title}</h2>
      <dl className="mt-3 grid border-y border-rule sm:grid-cols-2 sm:gap-x-8">
        {facts.map((f) => (
          <div key={f.label} className="grid grid-cols-[6rem_minmax(0,1fr)] gap-4 border-t border-rule py-2.5 text-caption first:border-t-0 sm:nth-2:border-t-0">
            <dt className="text-graphite">{f.label}</dt>
            <dd className="min-w-0 [overflow-wrap:anywhere] text-ink tabular-nums">{f.value}</dd>
          </div>
        ))}
      </dl>
    </header>
  );
}

/** 입력 구역 — 제목이 있는 판 하나 */
export function FormSection({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <Section id={id} title={title}>
      {children}
    </Section>
  );
}

/** 공문 한 장 — 머리 · 본문 · 첨부가 같은 폭(57rem 안쪽)으로 읽힌다 (docs/16. 화면.md §6-1) */
export const sheetClass = 'mx-auto flex w-full max-w-[55rem] flex-col gap-8 py-2';
/** 표의 제목 링크 — ink · 500, 올리면 밑줄 */
export const rowLinkClass = 'font-medium text-ink underline decoration-transparent underline-offset-4 hover:decoration-ink';
/** 긴급 표시 — negative 글자 */
export const urgentClass = 'font-semibold whitespace-nowrap text-negative';
/** 보조 값 — graphite caption · 고정폭 숫자 */
export const quietClass = 'text-caption whitespace-nowrap text-graphite tabular-nums';
