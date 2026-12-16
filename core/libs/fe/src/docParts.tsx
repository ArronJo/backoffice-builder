'use client';
/*
 * 문서 · 데이터 화면 공통 조각 — 업무 화면(CrudScreen) · 유출 공지(PiiBreachPages)가 함께 쓴다.
 * 모양: UI Pattern Atlas 패턴 상세 화면(종류 꼬리표 · 번호 · 제목 · rule 로 나눈 사실 표) · file-upload · bulk-actions (ui/*)
 */
import { useRef, type ReactNode } from 'react';
import { Button, cx, Field, useFieldIds } from './ui';
import type { ButtonProps } from './ui/button';

/** 문서 머리 — 위 줄(상태 · 종류)과 문서 번호, 제목(title 28), 사실 표(넓으면 두 칸, 칸 사이 rule) */
export function DocHeader({ mark, number, title, facts }: { mark: ReactNode; number: string; title: ReactNode; facts: readonly { label: string; value: ReactNode }[] }) {
  return (
    <header className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        {mark}
        <span className="font-mono text-micro text-graphite">{number}</span>
      </div>
      <h2 className="text-title font-semibold break-keep text-ink">{title}</h2>
      {facts.length > 0 && (
        <dl className="mt-2 grid border-t border-rule sm:grid-cols-2">
          {facts.map((f, i) => (
            <div key={`${f.label}-${i}`} className="grid grid-cols-[8.5rem_1fr] gap-3 border-b border-rule py-2.5 sm:odd:pr-6 sm:even:border-l sm:even:pl-6">
              <dt className="text-caption whitespace-nowrap text-graphite">{f.label}</dt>
              <dd className="min-w-0 text-caption break-words text-ink">{f.value}</dd>
            </div>
          ))}
        </dl>
      )}
    </header>
  );
}

/** 직접 만든 입력(에디터 등)의 이름표 · 설명 틀 — 이름표는 span(에디터는 label 로 묶을 수 없다) */
export function FieldFrame({
  label,
  description,
  required,
  descriptionPosition = 'above',
  children,
}: {
  label: ReactNode;
  description?: ReactNode;
  required?: boolean;
  descriptionPosition?: 'above' | 'below';
  children: ReactNode;
}) {
  const f = useFieldIds(undefined, { description });
  return (
    <Field {...f} labelAs="span" label={label} description={description} required={required} descriptionPosition={descriptionPosition}>
      <div role="group" aria-labelledby={`${f.inputId}-label`} aria-describedby={f.describedBy}>
        {children}
      </div>
    </Field>
  );
}

/** 파일 고르기 버튼 — 숨긴 파일 칸을 연다. 고른 뒤 칸을 비워 같은 파일을 다시 고를 수 있다 */
export function FilePickButton({
  accept,
  multiple,
  onFiles,
  children,
  ...button
}: Omit<ButtonProps, 'onClick' | 'children'> & { accept: string; multiple?: boolean; onFiles: (files: File[]) => void; children: ReactNode }) {
  const input = useRef<HTMLInputElement>(null);
  return (
    <>
      <Button {...button} onClick={() => input.current?.click()}>
        {children}
      </Button>
      <input
        ref={input}
        type="file"
        accept={accept}
        multiple={multiple}
        hidden
        tabIndex={-1}
        onChange={(e) => {
          const files = Array.from(e.currentTarget.files ?? []);
          e.currentTarget.value = '';
          if (files.length > 0) onFiles(files);
        }}
      />
    </>
  );
}

/** 여러 줄을 고르면 뜨는 작업 막대 — ink 바탕 · 고른 수가 늘 보인다(Atlas bulk-actions). 고른 것이 없으면 [idle] 안내만 */
export function BulkBar({ count, label, idle, onClear, children }: { count: number; label: string; idle?: ReactNode; onClear: () => void; children: ReactNode }) {
  if (count === 0) return idle ? <p className="text-caption text-graphite">{idle}</p> : null;
  return (
    <div role="toolbar" aria-label={label} className="flex flex-wrap items-center gap-2 rounded-surface bg-ink px-4 py-2 text-paper">
      <span className="text-caption font-medium tabular-nums" aria-live="polite">
        {count}명 선택
      </span>
      <button type="button" onClick={onClear} className="rounded-control px-2 py-1 text-caption text-paper/70 underline-offset-4 hover:text-paper hover:underline">
        선택 해제
      </button>
      <span className="grow" />
      {children}
    </div>
  );
}

/** ink 막대 안 버튼 — paper 바탕 · ink 글자 */
export const onInkButton = cx(
  'inline-flex h-8 items-center rounded-control bg-paper px-3 text-caption font-medium text-ink hover:bg-paper/90',
  'disabled:pointer-events-none disabled:opacity-50',
);
