'use client';
/*
 * 입력 칸 — UI Pattern Atlas 패턴(text-field · password-field · textarea · select · date-input · search-field · tag-input)의 구조를 옮기고,
 * 모양은 사이트 검색칸(rounded-input · rule-strong 테두리 · 포커스 ink 테두리 + ink 고리)으로 맞췄다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 *
 * 공통: 이름표(label) → 칸 → 설명(description) · 오류(error). 칸은 aria-describedby 로 설명 · 오류를, aria-invalid 로 오류 여부를 알린다.
 * onChange 는 브라우저 이벤트 그대로다 — e.currentTarget.value 로 읽는다
 */
import { ChevronDown16Regular, Dismiss16Regular, Eye20Regular, EyeOff20Regular, Search20Regular } from '@fluentui/react-icons';
import { useEffect, useId, useRef, useState, type ComponentPropsWithRef, type KeyboardEvent, type ReactNode } from 'react';
import { cx } from './cx';

export type FieldSize = 'sm' | 'md';

/** 이름표 · 설명 · 오류 — 모든 입력 칸이 함께 받는다 */
export type FieldProps = {
  label?: ReactNode;
  description?: ReactNode;
  error?: ReactNode;
  required?: boolean;
  /** 설명을 칸 위에 둘지 아래에 둘지 — 기본 아래 (Atlas) */
  descriptionPosition?: 'above' | 'below';
  /** 이름표를 화면에서 숨긴다(화면 낭독기는 읽는다) — 찾기 줄처럼 자리표시로 뜻이 보일 때 */
  hideLabel?: boolean;
  /** 바깥 틀(div)의 클래스 — 폭 등 */
  className?: string;
};

/** 칸 모양 클래스 — 직접 만든 입력에도 쓴다 */
export function inputClassName(size: FieldSize = 'md', extra?: string): string {
  return cx(
    'block w-full min-w-0 rounded-input border border-rule-strong bg-paper px-3 text-caption text-ink placeholder:text-subtle',
    'focus:border-ink focus:ring-1 focus:ring-ink focus:outline-none',
    'disabled:cursor-not-allowed disabled:bg-field disabled:text-subtle read-only:bg-field',
    'aria-invalid:border-negative aria-invalid:focus:ring-negative',
    size === 'sm' ? 'h-8' : 'h-9',
    extra,
  );
}

/** 이름표 · 설명 · 오류 칸 번호 — 칸 하나에 붙인다 */
export function useFieldIds(id: string | undefined, f: Pick<FieldProps, 'description' | 'error'>, describedBy?: string) {
  const auto = useId();
  const inputId = id ?? auto;
  const descId = f.description ? `${inputId}-desc` : undefined;
  const errId = f.error ? `${inputId}-err` : undefined;
  const ids = [describedBy, descId, errId].filter(Boolean).join(' ');
  return { inputId, descId, errId, describedBy: ids || undefined, invalid: f.error ? true : undefined };
}

/** 이름표 · 설명 · 오류 틀 — 칸(children)을 감싼다. 직접 만든 입력에도 쓴다 */
export function Field({
  inputId,
  descId,
  errId,
  label,
  description,
  error,
  required,
  descriptionPosition = 'below',
  hideLabel,
  className,
  labelAs = 'label',
  children,
}: FieldProps & { inputId: string; descId?: string; errId?: string; labelAs?: 'label' | 'span'; children: ReactNode }) {
  const desc = description ? (
    <p id={descId} className={cx('text-micro text-graphite', descriptionPosition === 'above' ? 'mb-1.5' : 'mt-1.5')}>
      {description}
    </p>
  ) : null;
  const LabelTag = labelAs;
  return (
    <div className={cx('min-w-0', className)}>
      {label && (
        <LabelTag
          {...(labelAs === 'label' ? { htmlFor: inputId } : { id: `${inputId}-label` })}
          className={cx('mb-1.5 flex items-baseline gap-1 text-caption font-medium text-ink', hideLabel && 'sr-only')}
        >
          {label}
          {required && (
            <span aria-hidden="true" className="text-negative">
              *
            </span>
          )}
        </LabelTag>
      )}
      {descriptionPosition === 'above' && desc}
      {children}
      {descriptionPosition === 'below' && desc}
      {error && (
        <p id={errId} className="mt-1.5 text-micro text-negative">
          {error}
        </p>
      )}
    </div>
  );
}

type InputBase = Omit<ComponentPropsWithRef<'input'>, 'size' | 'className'> & FieldProps & { size?: FieldSize; inputClassName?: string };

/** 글자 칸 — [leftSection] · [rightSection] 은 칸 안 왼쪽 · 오른쪽(아이콘 · 단위 등) */
export function TextField({
  label,
  description,
  error,
  required,
  descriptionPosition,
  hideLabel,
  className,
  size = 'md',
  inputClassName: extra,
  leftSection,
  rightSection,
  id,
  'aria-describedby': describedBy,
  ...rest
}: InputBase & { leftSection?: ReactNode; rightSection?: ReactNode }) {
  const f = useFieldIds(id, { description, error }, describedBy);
  return (
    <Field {...f} label={label} description={description} error={error} required={required} descriptionPosition={descriptionPosition} hideLabel={hideLabel} className={className}>
      <div className="relative">
        {leftSection && <span className="pointer-events-none absolute inset-y-0 left-3 flex items-center text-graphite">{leftSection}</span>}
        <input
          id={f.inputId}
          required={required}
          aria-invalid={f.invalid}
          aria-describedby={f.describedBy}
          className={inputClassName(size, cx(leftSection ? 'pl-10' : undefined, rightSection ? 'pr-10' : undefined, extra))}
          {...rest}
        />
        {rightSection && <span className="absolute inset-y-0 right-1 flex items-center">{rightSection}</span>}
      </div>
    </Field>
  );
}

/**
 * 비밀번호 칸 — 오른쪽 눈 버튼을 클릭하시면 입력한 비밀번호가 보인다 (NIST SP 800-63B Rev.4 §3.1.1.2).
 * 처음에는 가려 있고, 제출하거나 칸을 비우거나 화면을 떠나면 다시 가린다 — 어깨너머로 보이는 시간을 줄인다
 */
export function PasswordField({ value, onChange, ...rest }: Omit<InputBase, 'type' | 'value' | 'ref'> & { value: string }) {
  const [shown, setShown] = useState(false);
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const form = ref.current?.form;
    if (!form) return;
    const hide = () => setShown(false);
    form.addEventListener('submit', hide);
    return () => form.removeEventListener('submit', hide);
  }, []);
  // 칸이 비면 늘 가린다 — 다음 입력이 처음부터 보이지 않게
  const visible = shown && value !== '';
  const label = visible ? '비밀번호 가리기' : '비밀번호 보기';
  return (
    <TextField
      {...rest}
      ref={ref}
      type={visible ? 'text' : 'password'}
      value={value}
      onChange={(e) => {
        if (e.currentTarget.value === '') setShown(false);
        onChange?.(e);
      }}
      spellCheck={false}
      autoCapitalize="off"
      autoCorrect="off"
      // Edge 가 붙이는 자체 보기 버튼을 끈다 — 우리 버튼과 둘이 되지 않게 (docs/16. 화면.md §1-21)
      inputClassName="[&::-ms-reveal]:hidden"
      rightSection={
        <button
          type="button"
          aria-label={label}
          aria-pressed={visible}
          title={label}
          onClick={() => setShown(!visible)}
          className="grid size-8 place-items-center rounded-control text-graphite hover:bg-field hover:text-ink"
        >
          {visible ? <EyeOff20Regular aria-hidden="true" /> : <Eye20Regular aria-hidden="true" />}
        </button>
      }
    />
  );
}

/** 여러 줄 글자 칸 — [rows] 기본 4 */
export function Textarea({
  label,
  description,
  error,
  required,
  descriptionPosition,
  hideLabel,
  className,
  id,
  rows = 4,
  'aria-describedby': describedBy,
  ...rest
}: Omit<ComponentPropsWithRef<'textarea'>, 'className'> & FieldProps) {
  const f = useFieldIds(id, { description, error }, describedBy);
  return (
    <Field {...f} label={label} description={description} error={error} required={required} descriptionPosition={descriptionPosition} hideLabel={hideLabel} className={className}>
      <textarea
        id={f.inputId}
        rows={rows}
        required={required}
        aria-invalid={f.invalid}
        aria-describedby={f.describedBy}
        className={inputClassName('md', 'h-auto resize-y py-2 leading-6')}
        {...rest}
      />
    </Field>
  );
}

export type SelectOption = string | { value: string; label: string; disabled?: boolean };

/** 고르기 — 브라우저 기본 select(키보드 · 모바일 선택기 그대로). [data] 또는 children(option) 으로 항목을 준다. [placeholder] 는 값 없는 첫 항목 */
export function Select({
  label,
  description,
  error,
  required,
  descriptionPosition,
  hideLabel,
  className,
  size = 'md',
  data,
  placeholder,
  id,
  children,
  'aria-describedby': describedBy,
  ...rest
}: Omit<ComponentPropsWithRef<'select'>, 'size' | 'className'> & FieldProps & { size?: FieldSize; data?: readonly SelectOption[]; placeholder?: string }) {
  const f = useFieldIds(id, { description, error }, describedBy);
  return (
    <Field {...f} label={label} description={description} error={error} required={required} descriptionPosition={descriptionPosition} hideLabel={hideLabel} className={className}>
      <div className="relative">
        <select
          id={f.inputId}
          required={required}
          aria-invalid={f.invalid}
          aria-describedby={f.describedBy}
          className={inputClassName(size, 'cursor-pointer appearance-none pr-9')}
          {...rest}
        >
          {placeholder !== undefined && <option value="">{placeholder}</option>}
          {data?.map((o) =>
            typeof o === 'string' ? (
              <option key={o} value={o}>
                {o}
              </option>
            ) : (
              <option key={o.value} value={o.value} disabled={o.disabled}>
                {o.label}
              </option>
            ),
          )}
          {children}
        </select>
        <ChevronDown16Regular aria-hidden="true" className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-graphite" />
      </div>
    </Field>
  );
}

/** 날짜 · 시각 칸 — 브라우저 기본 선택기. [kind] 기본 datetime-local(값 'YYYY-MM-DDTHH:mm') */
export function DateTimeInput({ kind = 'datetime-local', ...rest }: Omit<InputBase, 'type'> & { kind?: 'datetime-local' | 'date' | 'time' | 'month' }) {
  return <TextField type={kind} {...rest} />;
}

/** 찾기 칸 — 왼쪽 돋보기, 글자가 있으면 오른쪽 지우기 버튼([onClear]). 이름표가 없으면 aria-label 을 준다 */
export function SearchField({ onClear, value, ...rest }: Omit<InputBase, 'type'> & { onClear?: () => void }) {
  return (
    <TextField
      type="search"
      value={value}
      leftSection={<Search20Regular aria-hidden="true" />}
      inputClassName="[&::-webkit-search-cancel-button]:hidden"
      rightSection={
        onClear && value ? (
          <button
            type="button"
            onClick={onClear}
            aria-label="찾는 말 지우기"
            title="찾는 말 지우기"
            className="grid size-7 place-items-center rounded-full text-graphite hover:bg-field hover:text-ink"
          >
            <Dismiss16Regular aria-hidden="true" />
          </button>
        ) : undefined
      }
      {...rest}
    />
  );
}

/**
 * 꼬리표 입력 — 글자를 쓰고 Enter · 쉼표를 입력하시면 꼬리표가 됩니다. 빈 칸에서 Backspace 는 마지막 꼬리표를 지운다.
 * [validate] 가 문구를 돌려주면 넣지 않고 그 문구를 오류로 보인다. 같은 값은 한 번만 들어간다
 */
export function TagInput({
  value,
  onChange,
  label,
  description,
  error,
  required,
  descriptionPosition,
  hideLabel,
  className,
  placeholder,
  validate,
  max,
  disabled,
  id,
}: FieldProps & {
  value: readonly string[];
  onChange: (next: string[]) => void;
  placeholder?: string;
  validate?: (tag: string) => string | null;
  max?: number;
  disabled?: boolean;
  id?: string;
}) {
  const [draft, setDraft] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const shownError = problem ?? error;
  const f = useFieldIds(id, { description, error: shownError });
  const full = max !== undefined && value.length >= max;
  const add = (raw: string) => {
    const t = raw.trim();
    if (!t) return;
    const bad = validate?.(t) ?? null;
    if (bad) return setProblem(bad);
    setProblem(null);
    if (!value.includes(t)) onChange([...value, t]);
    setDraft('');
  };
  const onKey = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.nativeEvent.isComposing) return; // 한글 조합 중 Enter 는 글자 확정이다
    if (e.key === 'Enter' || e.key === ',') {
      e.preventDefault();
      add(draft);
    } else if (e.key === 'Backspace' && draft === '' && value.length > 0) {
      onChange(value.slice(0, -1));
    }
  };
  return (
    <Field
      {...f}
      label={label}
      description={description}
      error={shownError}
      required={required}
      descriptionPosition={descriptionPosition}
      hideLabel={hideLabel}
      className={className}
    >
      <div
        className={cx(
          'flex min-h-9 w-full flex-wrap items-center gap-1 rounded-input border border-rule-strong bg-paper px-2 py-1 focus-within:border-ink focus-within:ring-1 focus-within:ring-ink',
          shownError ? 'border-negative' : undefined,
          disabled && 'bg-field',
        )}
      >
        <ul className="contents" aria-label="입력한 꼬리표">
          {value.map((t) => (
            <li key={t} className="inline-flex h-6 items-center gap-1 rounded-tag bg-field px-2 text-micro font-medium text-ink">
              {t}
              {!disabled && (
                <button
                  type="button"
                  onClick={() => onChange(value.filter((v) => v !== t))}
                  aria-label={`${t} 지우기`}
                  title={`${t} 지우기`}
                  className="-mr-1 grid size-4 place-items-center rounded-tag hover:bg-ink/10"
                >
                  <Dismiss16Regular aria-hidden="true" className="size-3" />
                </button>
              )}
            </li>
          ))}
        </ul>
        <input
          id={f.inputId}
          value={draft}
          disabled={disabled || full}
          placeholder={full ? undefined : placeholder}
          aria-invalid={f.invalid}
          aria-describedby={f.describedBy}
          onChange={(e) => setDraft(e.currentTarget.value)}
          onKeyDown={onKey}
          onBlur={() => add(draft)}
          className="h-6 min-w-24 flex-1 bg-transparent text-caption text-ink placeholder:text-subtle focus:outline-none"
        />
      </div>
    </Field>
  );
}
