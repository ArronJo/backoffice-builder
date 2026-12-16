/*
 * 화면 틀 — 화면 · 판 · 절 · 제목 · 설명 목록. UI Pattern Atlas 사이트 틀(DESIGN.md: 그림자 없이 rule 테두리 · rounded-surface,
 * 제목은 display 40 / title 28 / headword 19)과 패턴(card · description-list)을 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * 간격 (docs/16. 화면.md §7 과 같은 값): 절 사이 gap-6(24px) · 칸 사이 gap-4(16px) · 판 안쪽 p-6(24px)
 */
import type { HTMLAttributes, ReactNode } from 'react';
import { cx } from './cx';

/** 화면 몸통 — 세로로 절을 쌓는다(gap-6). 폭은 max-w-wide(90rem) */
export function Page({ children, className, narrow }: { children: ReactNode; className?: string; narrow?: boolean }) {
  return <div className={cx('flex w-full flex-col gap-6', narrow ? 'max-w-[30rem]' : 'max-w-wide', className)}>{children}</div>;
}

/** 화면 제목 — title(28 · 600). 업무 화면에는 display(40) 가 커서 한 단계 낮췄다 (사용자 지적, 2026-12-08). [description] 은 제목 아래 body-sm 한 줄(graphite). [actions] 는 제목 오른쪽 버튼 */
export function PageTitle({ children, description, actions }: { children: ReactNode; description?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="flex flex-wrap items-end justify-between gap-4 pb-2">
      <div className="flex min-w-0 flex-col gap-3">
        <h1 className="text-title font-semibold text-ink">{children}</h1>
        {description && <p className="max-w-[57rem] text-body-sm text-graphite">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </div>
  );
}

/** 절 제목 — 기본 headword(19 · 600). [large] 는 기능 전체를 켜고 끄는 절처럼 한 단계 큰 title(28 · 500). [as] 로 h3 등 */
export function SectionTitle({
  children,
  id,
  large,
  as: Tag = 'h2',
  className,
}: {
  children: ReactNode;
  id?: string;
  large?: boolean;
  as?: 'h2' | 'h3' | 'h4';
  className?: string;
}) {
  return (
    <Tag id={id} className={cx('flex items-center gap-2 text-ink', large ? 'text-title font-medium' : 'text-headword font-semibold', className)}>
      {children}
    </Tag>
  );
}

/** 판 — rule 테두리 · rounded-surface · paper 바탕 · 그림자 없음. [padded] 기본 p-6 */
export function Card({ children, className, padded = true, ...rest }: HTMLAttributes<HTMLDivElement> & { padded?: boolean }) {
  return (
    <div className={cx('rounded-surface border border-rule bg-paper', padded && 'p-6', className)} {...rest}>
      {children}
    </div>
  );
}

/**
 * 절 — 판 + 머리(제목 · 설명 · 오른쪽 버튼) + 내용(gap-4). 제목이 절 이름(aria-labelledby)이 된다
 */
export function Section({
  id,
  title,
  description,
  actions,
  large,
  children,
  className,
}: {
  id?: string;
  title?: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
  large?: boolean;
  children: ReactNode;
  className?: string;
}) {
  const headId = id ? `${id}-title` : undefined;
  return (
    <section id={id} aria-labelledby={title ? headId : undefined} className={cx('flex flex-col gap-4 rounded-surface border border-rule bg-paper p-6', className)}>
      {(title || actions) && (
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0">
            {title && (
              <SectionTitle id={headId} large={large}>
                {title}
              </SectionTitle>
            )}
            {description && <p className="mt-1 text-caption text-graphite">{description}</p>}
          </div>
          {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
        </div>
      )}
      {children}
    </section>
  );
}

/** 찾기 줄 · 버튼 줄 — 판 안에 입력 · 버튼을 한 줄로(넘치면 다음 줄). 입력칸 아래 맞춤 */
export function Toolbar({ children, className, top }: { children: ReactNode; className?: string; top?: boolean }) {
  return <div className={cx('flex flex-wrap gap-4 rounded-surface border border-rule bg-paper px-6 py-4', top ? 'items-start' : 'items-end', className)}>{children}</div>;
}

/** 설명 목록 — 이름(graphite) · 값(ink) 짝. 넓으면 두 칸, 좁으면 위아래 */
export function DescriptionList({
  items,
  className,
  termWidth = 'sm:grid-cols-[12rem_1fr]',
}: {
  items: readonly { term: ReactNode; value: ReactNode }[];
  className?: string;
  termWidth?: string;
}) {
  return (
    <dl className={cx('divide-y divide-rule', className)}>
      {items.map((it, i) => (
        <div key={i} className={cx('grid gap-1 py-3 first:pt-0 last:pb-0 sm:gap-6', termWidth)}>
          <dt className="text-caption text-graphite">{it.term}</dt>
          <dd className="min-w-0 text-caption text-ink">{it.value}</dd>
        </div>
      ))}
    </dl>
  );
}

/** 가로 구분선 — rule */
export function Divider({ className }: { className?: string }) {
  return <hr className={cx('border-0 border-t border-rule', className)} />;
}
