'use client';
/*
 * 표 · 쪽 나누기 — UI Pattern Atlas 패턴(data-table · pagination)의 구조 · 클래스 · 쪽 번호 계산(getPageItems)을 옮기고 색을 사이트 토큰으로 바꿨다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 */
import { ArrowSort16Regular, ArrowSortDown16Regular, ArrowSortUp16Regular, ChevronLeft20Regular, ChevronRight20Regular } from '@fluentui/react-icons';
import type { HTMLAttributes, ReactNode, TdHTMLAttributes, ThHTMLAttributes } from 'react';
import { cx } from './cx';

/* ───────── 표 ───────── */

/** 표 틀 — 가로로 넘치면 틀 안에서 밀린다(본문이 흔들리지 않게). 테두리 rule · rounded-surface. [bare] 면 테두리 없이 */
export function TableWrap({ children, bare, className, ...rest }: HTMLAttributes<HTMLDivElement> & { bare?: boolean }) {
  return (
    <div className={cx('w-full overflow-x-auto', !bare && 'rounded-surface border border-rule bg-paper', className)} {...rest}>
      {children}
    </div>
  );
}

/** 표 — 머리줄 field 바탕, 줄 사이 rule 선, 올린 줄 옅은 field. 마지막 줄은 선 없음 */
export function Table({ children, className, ...rest }: HTMLAttributes<HTMLTableElement>) {
  return (
    <table className={cx('w-full border-collapse text-caption text-ink [&_tbody_tr:last-child>td]:border-b-0 [&_tbody_tr:hover]:bg-field/60', className)} {...rest}>
      {children}
    </table>
  );
}

/** 머리 칸 — [numeric] 이면 오른쪽 맞춤 */
export function Th({ children, numeric, className, ...rest }: ThHTMLAttributes<HTMLTableCellElement> & { numeric?: boolean }) {
  return (
    <th
      scope="col"
      className={cx('border-b border-rule bg-field px-4 py-2.5 font-medium whitespace-nowrap text-graphite', numeric ? 'text-right' : 'text-left', className)}
      {...rest}
    >
      {children}
    </th>
  );
}

/** 칸 — [numeric] 이면 오른쪽 맞춤 · 고정폭 숫자, [wrap] 이면 줄바꿈 허용(기본은 한 줄) */
export function Td({ children, numeric, wrap, className, ...rest }: TdHTMLAttributes<HTMLTableCellElement> & { numeric?: boolean; wrap?: boolean }) {
  return (
    <td className={cx('border-b border-rule px-4 py-2.5 align-middle', numeric ? 'text-right tabular-nums' : 'text-left', !wrap && 'whitespace-nowrap', className)} {...rest}>
      {children}
    </td>
  );
}

/** 표 안의 '없습니다' 줄 — 칸 수[colSpan] 만큼 펼친다 */
export function EmptyRow({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  return (
    <tr>
      <td colSpan={colSpan} className="px-4 py-6 text-center text-caption text-graphite">
        {children}
      </td>
    </tr>
  );
}

/**
 * 정렬 머리 칸 — 머리 칸 안의 버튼. 정렬 전에는 옅은 ⇅, 정렬하면 그 방향 화살표 · ink 글자. 화면 낭독기에는 aria-sort 로 알린다.
 * [dir] null 은 정렬 안 됨
 */
export function SortHeader({
  label,
  dir,
  onClick,
  title,
  numeric,
  className,
}: {
  label: ReactNode;
  dir: 'asc' | 'desc' | null;
  onClick: () => void;
  title?: string;
  numeric?: boolean;
  className?: string;
}) {
  const Icon = dir === null ? ArrowSort16Regular : dir === 'asc' ? ArrowSortUp16Regular : ArrowSortDown16Regular;
  return (
    <Th numeric={numeric} aria-sort={dir === null ? 'none' : dir === 'asc' ? 'ascending' : 'descending'} className={className}>
      <button
        type="button"
        onClick={onClick}
        title={title}
        data-on={dir !== null || undefined}
        className={cx(
          'group inline-flex cursor-pointer items-center gap-1 rounded-tag font-medium whitespace-nowrap hover:text-ink data-on:text-ink',
          numeric && 'flex-row-reverse',
        )}
      >
        {label}
        <Icon aria-hidden="true" className="shrink-0 text-subtle group-hover:text-graphite group-data-on:text-ink" />
      </button>
    </Th>
  );
}

/* ───────── 쪽 나누기 ───────── */

export type PageItem = number | 'ellipsis-start' | 'ellipsis-end';

/** 보일 쪽 번호 — 처음 · 끝 · 지금 쪽과 양옆 [sibling] 개, 사이가 비면 줄임표 */
export function getPageItems(page: number, totalPages: number, sibling = 1): PageItem[] {
  const maxVisible = sibling * 2 + 5;
  if (totalPages <= maxVisible) return Array.from({ length: totalPages }, (_, i) => i + 1);
  const start = Math.max(page - sibling, 2);
  const end = Math.min(page + sibling, totalPages - 1);
  if (start <= 3) return [...Array.from({ length: maxVisible - 2 }, (_, i) => i + 1), 'ellipsis-end', totalPages];
  if (end >= totalPages - 2) {
    const n = maxVisible - 2;
    return [1, 'ellipsis-start', ...Array.from({ length: n }, (_, i) => totalPages - n + 1 + i)];
  }
  return [1, 'ellipsis-start', ...Array.from({ length: end - start + 1 }, (_, i) => start + i), 'ellipsis-end', totalPages];
}

const ITEM = 'grid h-8 min-w-8 place-items-center rounded-control px-2 text-caption font-medium tabular-nums';

/** 쪽 번호 — 이전 · 번호들 · 다음. 지금 쪽은 ink 바탕(aria-current=page). [label] 은 nav 이름 */
export function Pagination({ page, pageCount, onChange, label }: { page: number; pageCount: number; onChange: (page: number) => void; label: string }) {
  const last = Math.max(1, pageCount);
  return (
    <nav aria-label={label}>
      <ul className="flex flex-wrap items-center gap-1">
        <li>
          <button
            type="button"
            onClick={() => onChange(page - 1)}
            disabled={page <= 1}
            aria-label="이전 페이지"
            title="이전 페이지"
            className={cx(ITEM, 'text-graphite hover:bg-field hover:text-ink disabled:pointer-events-none disabled:opacity-40')}
          >
            <ChevronLeft20Regular aria-hidden="true" />
          </button>
        </li>
        {getPageItems(page, last).map((item) =>
          typeof item === 'number' ? (
            <li key={item}>
              <button
                type="button"
                onClick={() => onChange(item)}
                aria-current={item === page ? 'page' : undefined}
                aria-label={`${item} 페이지`}
                className={cx(ITEM, 'text-graphite hover:bg-field hover:text-ink aria-[current=page]:bg-ink aria-[current=page]:text-paper')}
              >
                {item}
              </button>
            </li>
          ) : (
            <li key={item} aria-hidden="true" className={cx(ITEM, 'text-subtle')}>
              …
            </li>
          ),
        )}
        <li>
          <button
            type="button"
            onClick={() => onChange(page + 1)}
            disabled={page >= last}
            aria-label="다음 페이지"
            title="다음 페이지"
            className={cx(ITEM, 'text-graphite hover:bg-field hover:text-ink disabled:pointer-events-none disabled:opacity-40')}
          >
            <ChevronRight20Regular aria-hidden="true" />
          </button>
        </li>
      </ul>
    </nav>
  );
}
