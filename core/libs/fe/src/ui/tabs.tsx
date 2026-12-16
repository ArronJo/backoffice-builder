'use client';
/*
 * 탭 — UI Pattern Atlas 패턴(tabs)과 사이트 상세 화면의 '미리보기 · 코드' 탭(고른 탭 아래 ink 밑줄)을 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * WAI-ARIA 탭: 방향키 좌우 · Home · End 로 옮기면 바로 고른다(automatic activation), 고른 탭만 Tab 순서에 든다(roving tabIndex)
 */
import { useId, useRef, useState, type KeyboardEvent, type ReactNode } from 'react';
import { cx } from './cx';

export type TabItem<V extends string = string> = {
  value: V;
  label: ReactNode;
  /** 탭 내용 — 없으면 탭 줄만 그리고 내용은 부모가 [value] 를 보고 그린다 */
  content?: ReactNode;
  disabled?: boolean;
};

export function Tabs<V extends string>({
  label,
  items,
  value,
  defaultValue,
  onChange,
  className,
  panelClassName = 'pt-4',
}: {
  /** 탭 줄의 이름(화면 낭독기) */
  label: string;
  items: readonly TabItem<V>[];
  value?: V;
  defaultValue?: V;
  onChange?: (value: V) => void;
  className?: string;
  panelClassName?: string;
}) {
  const [own, setOwn] = useState<V | undefined>(defaultValue ?? items[0]?.value);
  const selected = value ?? own;
  const refs = useRef(new Map<string, HTMLButtonElement>());
  const base = useId();
  const enabled = items.filter((i) => !i.disabled);
  const select = (v: V) => {
    setOwn(v);
    onChange?.(v);
  };
  const onKey = (e: KeyboardEvent<HTMLButtonElement>, v: V) => {
    const i = enabled.findIndex((t) => t.value === v);
    const last = enabled.length - 1;
    const next = e.key === 'ArrowRight' ? (i === last ? 0 : i + 1) : e.key === 'ArrowLeft' ? (i === 0 ? last : i - 1) : e.key === 'Home' ? 0 : e.key === 'End' ? last : -1;
    const item = enabled.at(next);
    if (next < 0 || !item) return;
    e.preventDefault();
    select(item.value);
    refs.current.get(item.value)?.focus();
  };
  const hasPanels = items.some((i) => i.content !== undefined);
  return (
    <div className={className}>
      <div role="tablist" aria-label={label} className="flex gap-1 overflow-x-auto border-b border-rule">
        {items.map((item) => {
          const on = item.value === selected;
          return (
            <button
              key={item.value}
              ref={(el) => {
                if (el) refs.current.set(item.value, el);
                else refs.current.delete(item.value);
              }}
              type="button"
              role="tab"
              id={`${base}-tab-${item.value}`}
              aria-selected={on}
              aria-controls={hasPanels ? `${base}-panel-${item.value}` : undefined}
              tabIndex={on ? 0 : -1}
              disabled={item.disabled}
              onClick={() => select(item.value)}
              onKeyDown={(e) => onKey(e, item.value)}
              className={cx(
                '-mb-px inline-flex shrink-0 items-center gap-1.5 border-b-2 border-transparent px-3 py-2 text-caption font-medium whitespace-nowrap text-graphite',
                'hover:text-ink aria-selected:border-ink aria-selected:text-ink disabled:cursor-not-allowed disabled:opacity-50',
              )}
            >
              {item.label}
            </button>
          );
        })}
      </div>
      {hasPanels &&
        items.map((item) => (
          <div
            key={item.value}
            role="tabpanel"
            id={`${base}-panel-${item.value}`}
            aria-labelledby={`${base}-tab-${item.value}`}
            hidden={item.value !== selected}
            tabIndex={0}
            className={panelClassName}
          >
            {item.value === selected ? item.content : null}
          </div>
        ))}
    </div>
  );
}
