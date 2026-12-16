'use client';
/*
 * 고르기 부품 — UI Pattern Atlas 패턴(checkbox · radio-group · switch · segmented-control)과 사이트 분류 탭(CategoryFilter: 고른 것만 marker 바탕)을 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * 모두 브라우저 기본 요소(input · button role=switch) 위에 지어 키보드 · 폼 동작을 브라우저에 맡긴다
 */
import { useEffect, useId, useRef, type ChangeEvent, type ReactNode } from 'react';
import { cx } from './cx';

export type ChoiceOption<V extends string = string> = { value: V; label: ReactNode; description?: ReactNode; disabled?: boolean };

/**
 * 체크 상자 — 브라우저 기본 checkbox(accent ink). onChange 는 브라우저 이벤트(e.currentTarget.checked), onCheckedChange 는 참거짓.
 * [indeterminate] 는 '일부 고름'(전체 선택 상자)
 */
export function Checkbox({
  label,
  description,
  checked,
  onChange,
  onCheckedChange,
  indeterminate,
  disabled,
  className,
  id,
  ...rest
}: {
  label: ReactNode;
  description?: ReactNode;
  checked: boolean;
  onChange?: (e: ChangeEvent<HTMLInputElement>) => void;
  onCheckedChange?: (checked: boolean) => void;
  indeterminate?: boolean;
  disabled?: boolean;
  className?: string;
  id?: string;
  name?: string;
  value?: string;
  required?: boolean;
  'aria-label'?: string;
}) {
  const ref = useRef<HTMLInputElement>(null);
  const auto = useId();
  const inputId = id ?? auto;
  useEffect(() => {
    if (ref.current) ref.current.indeterminate = indeterminate === true;
  }, [indeterminate]);
  return (
    <div className={cx('flex items-start gap-2', className)}>
      <input
        ref={ref}
        id={inputId}
        type="checkbox"
        checked={checked}
        disabled={disabled}
        aria-describedby={description ? `${inputId}-desc` : undefined}
        onChange={(e) => {
          onChange?.(e);
          onCheckedChange?.(e.currentTarget.checked);
        }}
        className="mt-[3px] size-4 shrink-0 cursor-pointer accent-ink disabled:cursor-not-allowed"
        {...rest}
      />
      <div className="min-w-0">
        <label htmlFor={inputId} className={cx('text-caption text-ink', disabled ? 'cursor-not-allowed text-subtle' : 'cursor-pointer')}>
          {label}
        </label>
        {description && (
          <p id={`${inputId}-desc`} className="text-micro text-graphite">
            {description}
          </p>
        )}
      </div>
    </div>
  );
}

type GroupBase = {
  label: ReactNode;
  description?: ReactNode;
  error?: ReactNode;
  required?: boolean;
  hideLabel?: boolean;
  orientation?: 'vertical' | 'horizontal';
  className?: string;
};

function Group({
  label,
  description,
  error,
  required,
  hideLabel,
  orientation = 'vertical',
  className,
  descId,
  errId,
  children,
}: GroupBase & { descId: string; errId: string; children: ReactNode }) {
  return (
    <fieldset className={cx('min-w-0', className)} aria-describedby={[description ? descId : '', error ? errId : ''].join(' ').trim() || undefined}>
      <legend className={cx('mb-1.5 flex items-baseline gap-1 text-caption font-medium text-ink', hideLabel && 'sr-only')}>
        {label}
        {required && (
          <span aria-hidden="true" className="text-negative">
            *
          </span>
        )}
      </legend>
      <div className={cx('flex', orientation === 'vertical' ? 'flex-col gap-2' : 'flex-wrap gap-x-5 gap-y-2')}>{children}</div>
      {description && (
        <p id={descId} className="mt-1.5 text-micro text-graphite">
          {description}
        </p>
      )}
      {error && (
        <p id={errId} className="mt-1.5 text-micro text-negative">
          {error}
        </p>
      )}
    </fieldset>
  );
}

/** 체크 상자 묶음 — 여러 개를 고른다. [value] 는 고른 값들 */
export function CheckboxGroup<V extends string>({
  options,
  value,
  onChange,
  disabled,
  ...g
}: GroupBase & { options: readonly ChoiceOption<V>[]; value: readonly V[]; onChange: (next: V[]) => void; disabled?: boolean }) {
  const id = useId();
  return (
    <Group {...g} descId={`${id}-desc`} errId={`${id}-err`}>
      {options.map((o) => (
        <Checkbox
          key={o.value}
          label={o.label}
          description={o.description}
          disabled={disabled || o.disabled}
          checked={value.includes(o.value)}
          onCheckedChange={(on) => onChange(on ? [...value, o.value] : value.filter((v) => v !== o.value))}
        />
      ))}
    </Group>
  );
}

/** 라디오 묶음 — 하나만 고른다. 방향키로 옮겨 간다(브라우저 기본) */
export function RadioGroup<V extends string>({
  options,
  value,
  onChange,
  disabled,
  name,
  ...g
}: GroupBase & { options: readonly ChoiceOption<V>[]; value: V | null; onChange: (next: V) => void; disabled?: boolean; name?: string }) {
  const id = useId();
  const group = name ?? id;
  return (
    <Group {...g} descId={`${id}-desc`} errId={`${id}-err`}>
      {options.map((o) => {
        const oid = `${id}-${o.value}`;
        const off = disabled || o.disabled;
        return (
          <div key={o.value} className="flex items-start gap-2">
            <input
              id={oid}
              type="radio"
              name={group}
              value={o.value}
              checked={value === o.value}
              disabled={off}
              required={g.required}
              aria-describedby={o.description ? `${oid}-desc` : undefined}
              onChange={() => onChange(o.value)}
              className="mt-[3px] size-4 shrink-0 cursor-pointer accent-ink disabled:cursor-not-allowed"
            />
            <div className="min-w-0">
              <label htmlFor={oid} className={cx('text-caption text-ink', off ? 'cursor-not-allowed text-subtle' : 'cursor-pointer')}>
                {o.label}
              </label>
              {o.description && (
                <p id={`${oid}-desc`} className="text-micro text-graphite">
                  {o.description}
                </p>
              )}
            </div>
          </div>
        );
      })}
    </Group>
  );
}

/**
 * 켜고 끄기 — 바로 적용되는 설정(role=switch). 기본은 이름표 · 설명 왼쪽, 스위치 오른쪽 끝(Atlas).
 * [inline] 이면 스위치 바로 옆에 이름표
 */
export function Switch({
  label,
  description,
  checked,
  onCheckedChange,
  disabled,
  inline,
  className,
  id,
}: {
  label: ReactNode;
  description?: ReactNode;
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  disabled?: boolean;
  inline?: boolean;
  className?: string;
  id?: string;
}) {
  const auto = useId();
  const bid = id ?? auto;
  const button = (
    <button
      id={bid}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-describedby={description ? `${bid}-desc` : undefined}
      disabled={disabled}
      onClick={() => onCheckedChange(!checked)}
      className="group relative inline-flex h-6 w-11 shrink-0 cursor-pointer items-center rounded-full bg-rule-strong transition-colors aria-checked:bg-ink disabled:cursor-not-allowed disabled:opacity-50 motion-reduce:transition-none"
    >
      <span
        aria-hidden="true"
        className="size-5 translate-x-0.5 rounded-full bg-paper shadow-sm transition-transform group-aria-checked:translate-x-5.5 motion-reduce:transition-none"
      />
    </button>
  );
  const text = (
    <div className="min-w-0">
      <label htmlFor={bid} className="cursor-pointer text-caption font-medium text-ink">
        {label}
      </label>
      {description && (
        <p id={`${bid}-desc`} className="mt-0.5 text-micro text-graphite">
          {description}
        </p>
      )}
    </div>
  );
  return inline ? (
    <div className={cx('flex items-center gap-3', className)}>
      {button}
      {text}
    </div>
  ) : (
    <div className={cx('flex items-center justify-between gap-4', className)}>
      {text}
      {button}
    </div>
  );
}

export type SegmentOption<V extends string = string> = { value: V; label: ReactNode; count?: number; disabled?: boolean };

/**
 * 몇 개 중 하나 고르기 — 사이트 분류 탭 모양: 고른 것만 marker(형광펜) 바탕. 라디오 위에 지어 방향키로 옮겨 간다.
 * [label] 은 묶음 이름(기본은 화면 낭독기만), [count] 는 이름 뒤 작은 수
 */
export function SegmentedControl<V extends string>({
  label,
  showLabel,
  options,
  value,
  onChange,
  size = 'md',
  className,
}: {
  label: string;
  showLabel?: boolean;
  options: readonly SegmentOption<V>[];
  value: V;
  onChange: (value: V) => void;
  size?: 'sm' | 'md';
  className?: string;
}) {
  const name = useId();
  return (
    <fieldset className={cx('min-w-0', className)}>
      <legend className={showLabel ? 'mb-1.5 text-caption font-medium text-ink' : 'sr-only'}>{label}</legend>
      <div className="flex flex-wrap gap-1">
        {options.map((o) => (
          <label key={o.value} className="relative">
            <input type="radio" name={name} value={o.value} checked={o.value === value} disabled={o.disabled} onChange={() => onChange(o.value)} className="peer sr-only" />
            <span
              className={cx(
                'flex cursor-pointer items-center gap-1.5 rounded-control whitespace-nowrap text-graphite transition-colors hover:bg-field hover:text-ink motion-reduce:transition-none',
                'peer-checked:bg-marker peer-checked:font-medium peer-checked:text-marker-ink peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ink peer-checked:[&>[data-count]]:text-marker-ink/70',
                'peer-disabled:cursor-not-allowed peer-disabled:opacity-50',
                size === 'sm' ? 'min-h-8 px-2.5 text-caption' : 'min-h-9 px-3 text-body-sm',
              )}
            >
              {o.label}
              {o.count !== undefined && (
                <span aria-hidden="true" data-count="" className="text-micro text-subtle tabular-nums">
                  {o.count}
                </span>
              )}
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}
