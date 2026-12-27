'use client';
/*
 * 관리 화면(사용자관리 · 디바이스 · 접근 IP · 차단 IP · IP 위치 DB · 시스템 설정 · 업로드 파일) 공통 조각.
 * 부품(ui/*)에 없는 것만 둔다 — 찾기 줄 양식 · 표 줄 동작 · 코드 글자 · 둘째 줄 · 찾아 고르기(Combobox) · 파일 칸 · DB-IP 출처.
 * Combobox 는 UI Pattern Atlas 패턴(combobox)의 구조를 옮겼다 — 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3), MIT License, Copyright (c) 2026 ydj515
 */
import { ChevronRight16Regular, Dismiss16Regular } from '@fluentui/react-icons';
import { useEffect, useId, useState, type FormEvent, type KeyboardEvent, type ReactNode } from 'react';
import { Button, cx, Field, inputClassName, SourceNote, TextLink, useEscapeLayer, useFieldIds, type FieldProps } from './ui';

/** 찾기 줄 · 더하기 줄 양식 — Atlas filter bar: 입력 · 고르기 · 주 버튼을 한 줄에(넘치면 다음 줄). [top] 은 설명이 칸 아래에 있는 칸이 섞일 때 위 맞춤 */
export function FilterBar({
  onSubmit,
  label,
  top,
  bare,
  noValidate,
  children,
}: {
  onSubmit: (e: FormEvent<HTMLFormElement>) => void;
  label?: string;
  top?: boolean;
  /** 판 안(절 안)에 둘 때 — 테두리 없이 */
  bare?: boolean;
  noValidate?: boolean;
  children: ReactNode;
}) {
  return (
    <form
      onSubmit={onSubmit}
      aria-label={label}
      noValidate={noValidate}
      className={cx('flex flex-wrap gap-4', top ? 'items-start' : 'items-end', bare ? undefined : 'rounded-surface border border-rule bg-paper px-6 py-4')}
    >
      {children}
    </form>
  );
}

/** [top] 줄에서 이름표 없는 버튼을 입력칸 높이에 맞춘다 — 이름표 한 줄만큼 띄운다 */
export function AlignedAction({ children }: { children: ReactNode }) {
  return (
    <div className="flex flex-col">
      <span aria-hidden="true" className="mb-1.5 text-caption">
        &nbsp;
      </span>
      <div className="flex gap-2">{children}</div>
    </div>
  );
}

/** 표 줄 동작 — 조용한 글자 버튼 + 오른쪽 꺾쇠 (Atlas row action) */
export function RowAction({ children, onClick, label, chevron = true }: { children: ReactNode; onClick: () => void; label?: string; chevron?: boolean }) {
  return (
    <Button
      size="sm"
      variant="quiet"
      onClick={onClick}
      aria-label={label}
      rightIcon={chevron ? <ChevronRight16Regular aria-hidden="true" /> : undefined}
      className="-ml-2 text-ink"
    >
      {children}
    </Button>
  );
}

/** 코드 글자 — 부서 코드 · 해시 · IP 처럼 기계가 읽는 값. mono · micro · graphite */
export function Code({ children, className }: { children: ReactNode; className?: string }) {
  return <span className={cx('font-mono text-micro text-graphite', className)}>{children}</span>;
}

/** 글 속 코드 — 형식 안내의 예시 값 */
export function InlineCode({ children }: { children: ReactNode }) {
  return <code className="rounded-tag bg-field px-1 font-mono text-micro text-ink">{children}</code>;
}

/** 칸 안 둘째 줄 — 보조 값(시각 · 크기 등) */
export function Sub({ children }: { children: ReactNode }) {
  return <div className="mt-0.5 text-micro text-graphite">{children}</div>;
}

/** 보조 문단 — graphite caption */
export function Muted({ children, id, className }: { children: ReactNode; id?: string; className?: string }) {
  return (
    <p id={id} className={cx('text-caption text-graphite', className)}>
      {children}
    </p>
  );
}

/** DB-IP Lite 라이선스(CC BY 4.0) 표기 — 나라 · 위치를 보여 주는 화면에 둔다 (docs/06. 사용자 관리.md §4-7) */
export function DbIpSource({ title }: { title: string }) {
  return (
    <SourceNote title={title}>
      <TextLink href="https://db-ip.com" external>
        <cite>IP Geolocation by DB-IP</cite> (새 창)
      </TextLink>
    </SourceNote>
  );
}

export type ComboOption = { value: string; label: string };

/**
 * 찾아 고르기 — 글자를 입력하시면 목록이 좁혀지고, 위아래 방향키로 옮겨 Enter 로 고릅니다. Esc 는 목록을 닫습니다.
 * [value] '' 은 고르지 않음. [clearable] 이면 지우기 버튼. 고르지 않은 글자를 남기고 나가면 고른 값으로 되돌린다
 */
export function Combobox({
  options,
  value,
  onChange,
  placeholder,
  disabled,
  clearable,
  size = 'md',
  id,
  emptyText = '맞는 항목이 없습니다',
  className,
  ...field
}: FieldProps & {
  options: readonly (ComboOption | string)[];
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  disabled?: boolean;
  clearable?: boolean;
  size?: 'sm' | 'md';
  id?: string;
  emptyText?: string;
}) {
  const f = useFieldIds(id, field);
  const listId = useId();
  const opts = options.map((o) => (typeof o === 'string' ? { value: o, label: o } : o));
  const labelOf = (v: string) => opts.find((o) => o.value === v)?.label ?? '';
  const selectedLabel = labelOf(value);
  const [query, setQuery] = useState(selectedLabel);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  // 고른 값이 밖에서 바뀌면(초기화 · 목록 도착) 칸 글자를 맞춘다
  useEffect(() => {
    setQuery(selectedLabel);
  }, [selectedLabel]);
  useEscapeLayer(open, () => setOpen(false));

  const q = query.trim().toLowerCase();
  const typing = q !== '' && query !== selectedLabel;
  const matches = typing ? opts.filter((o) => o.label.toLowerCase().includes(q) || o.value.toLowerCase().includes(q)) : opts;
  const shown = matches.slice(0, 200);

  const pick = (o: ComboOption) => {
    onChange(o.value);
    setQuery(o.label);
    setOpen(false);
  };
  const onKey = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.nativeEvent.isComposing) return;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      if (!open) return setOpen(true);
      const d = e.key === 'ArrowDown' ? 1 : -1;
      setActive((a) => (a + d + shown.length) % Math.max(shown.length, 1));
    } else if (e.key === 'Enter' && open) {
      // 맞는 항목이 없어도 양식을 제출하지 않는다 — 고르지 않은 채(나라 전체 등) 저장되지 않게
      e.preventDefault();
      const o = shown.at(active);
      if (o) pick(o);
    }
  };
  const onBlur = () => {
    setOpen(false);
    if (query.trim() === '' && clearable) {
      if (value !== '') onChange('');
      setQuery('');
    } else setQuery(selectedLabel);
  };

  return (
    <Field {...f} {...field} className={cx('relative', className)}>
      <div className="relative">
        <input
          id={f.inputId}
          role="combobox"
          aria-expanded={open}
          aria-controls={listId}
          aria-autocomplete="list"
          aria-activedescendant={open && shown.at(active) ? `${listId}-o${active}` : undefined}
          aria-invalid={f.invalid}
          aria-describedby={f.describedBy}
          autoComplete="off"
          disabled={disabled}
          value={query}
          placeholder={placeholder}
          onChange={(e) => {
            setQuery(e.currentTarget.value);
            setActive(0);
            setOpen(true);
          }}
          onFocus={() => setOpen(true)}
          onClick={() => setOpen(true)}
          onBlur={onBlur}
          onKeyDown={onKey}
          className={inputClassName(size, clearable && value !== '' ? 'pr-9' : undefined)}
        />
        {clearable && value !== '' && !disabled && (
          <button
            type="button"
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => {
              onChange('');
              setQuery('');
            }}
            aria-label="고른 값 지우기"
            title="고른 값 지우기"
            className="absolute inset-y-0 right-1 my-auto grid size-7 place-items-center rounded-full text-graphite hover:bg-field hover:text-ink"
          >
            <Dismiss16Regular aria-hidden="true" />
          </button>
        )}
      </div>
      <ul
        id={listId}
        role="listbox"
        aria-label={typeof field.label === 'string' ? field.label : undefined}
        hidden={!open || disabled}
        className="absolute inset-x-0 z-30 mt-1 max-h-64 overflow-y-auto rounded-surface border border-rule bg-paper py-1 shadow-overlay"
      >
        {shown.map((o, i) => (
          // 키보드는 칸(combobox)이 받는다 — 방향키 · Enter 로 고르고 목록 항목은 초점을 받지 않는다 (WAI-ARIA combobox, aria-activedescendant)
          // eslint-disable-next-line jsx-a11y/click-events-have-key-events
          <li
            key={o.value}
            id={`${listId}-o${i}`}
            role="option"
            aria-selected={i === active}
            data-picked={o.value === value || undefined}
            // 목록을 클릭해도 초점은 칸에 남긴다
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => pick(o)}
            onMouseMove={() => setActive(i)}
            className="cursor-pointer px-3 py-1.5 text-caption text-ink aria-selected:bg-field data-picked:font-medium"
          >
            {o.label}
          </li>
        ))}
        {shown.length === 0 && <li className="px-3 py-1.5 text-caption text-graphite">{emptyText}</li>}
      </ul>
    </Field>
  );
}

/** 파일 칸 — 브라우저 기본 파일 고르기. 고른 파일 이름은 브라우저가 보여 준다 */
export function FileField({
  onFile,
  accept,
  id,
  disabled,
  initialFocus,
  ...field
}: FieldProps & { onFile: (file: File | null) => void; accept?: string; id?: string; disabled?: boolean; initialFocus?: boolean }) {
  const f = useFieldIds(id, field);
  return (
    <Field {...f} {...field}>
      <input
        id={f.inputId}
        type="file"
        accept={accept}
        disabled={disabled}
        required={field.required}
        aria-invalid={f.invalid}
        aria-describedby={f.describedBy}
        data-autofocus={initialFocus ? '' : undefined}
        onChange={(e) => onFile(e.currentTarget.files?.item(0) ?? null)}
        className={inputClassName(
          'md',
          'h-auto py-1.5 file:mr-3 file:h-6 file:cursor-pointer file:rounded-control file:border file:border-rule-strong file:bg-paper file:px-2 file:text-caption file:text-graphite hover:file:bg-field',
        )}
      />
    </Field>
  );
}
