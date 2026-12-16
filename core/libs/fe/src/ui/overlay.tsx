'use client';
/*
 * 떠 있는 부품 — 팝업(Modal) · 확인 팝업 · 팝오버 · 드롭다운 메뉴 · 툴팁.
 * UI Pattern Atlas 패턴(modal-dialog · confirmation-dialog · popover · dropdown-menu · tooltip)과 사이트의 '페이지 복사' 메뉴(rounded-surface · shadow-overlay)를 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 *
 * 팝업 규칙 (docs/16. 화면.md §1-23):
 *  - 안내 팝업: 오른쪽 위 닫기(aria-label "닫기") · Esc 로 닫힌다 · 배경을 클릭해도 닫히지 않는다(closeOnBackdrop 으로만 켠다) · 배경 딤 · 뒤 화면 스크롤 잠금.
 *  - 진행 · 긴급 팝업(onClose 없음 또는 dismissible=false): 닫기 버튼 · Esc · 배경 클릭 모두 없다.
 *  - Esc 는 맨 위 층(팝업 안의 메뉴 → 팝업 → …) 하나만 받는다 — useEscapeLayer.
 */
import { Dismiss20Regular } from '@fluentui/react-icons';
import { cloneElement, useCallback, useEffect, useId, useRef, useState, type CSSProperties, type KeyboardEvent, type ReactElement, type ReactNode, type RefObject } from 'react';
import { Button } from './button';
import { cx } from './cx';

/* ───────── Esc 층 ───────── */

type Layer = { id: number; handler: () => void };
const layers: Layer[] = [];
let seq = 0;
let listening = false;

function onEscape(e: globalThis.KeyboardEvent) {
  if (e.key !== 'Escape') return;
  const top = layers[layers.length - 1];
  if (!top) return;
  // 브라우저 기본 동작(<dialog> 의 cancel · 닫기)을 막는다 — 닫을지는 맨 위 층이 정한다
  e.preventDefault();
  e.stopPropagation();
  top.handler();
}

/**
 * Esc 층 — [active] 인 동안 층을 하나 쌓고, Esc 는 맨 위 층의 [handler] 하나만 부른다.
 * 닫을 수 없는 팝업은 빈 handler 로 층을 쌓아 Esc 를 막는다
 */
export function useEscapeLayer(active: boolean, handler: () => void): void {
  const ref = useRef(handler);
  useEffect(() => {
    ref.current = handler;
  });
  useEffect(() => {
    if (!active) return;
    const layer: Layer = { id: ++seq, handler: () => ref.current() };
    layers.push(layer);
    if (!listening) {
      window.addEventListener('keydown', onEscape, true);
      listening = true;
    }
    return () => {
      const i = layers.findIndex((l) => l.id === layer.id);
      if (i >= 0) layers.splice(i, 1);
      if (layers.length === 0 && listening) {
        window.removeEventListener('keydown', onEscape, true);
        listening = false;
      }
    };
  }, [active]);
}

/**
 * 팝업 공통 규칙 — 열려 있는 동안 뒤 화면 스크롤을 잠그고(html · body overflow hidden), Esc 를 받아 닫는다.
 * 진행 팝업(로그아웃 중 등)은 onClose 를 넘기지 않는다 — 사람이 닫을 수 없고 Esc 도 막는다 (docs/16. 화면.md §1-23).
 * 잠금은 닫히는 길과 상관없이 open 이 false 가 되거나 화면을 떠나면 풀린다. [Modal] 이 부른다
 */
export function usePopupRules(open: boolean, onClose?: () => void): void {
  const close = useRef(onClose);
  useEffect(() => {
    close.current = onClose;
  });
  useEscapeLayer(open, () => close.current?.());
  useEffect(() => {
    if (!open) return;
    lockScroll();
    return unlockScroll;
  }, [open]);
}

/** 스크롤 잠금 — 팝업이 겹쳐 열려도 마지막 것이 닫힐 때 한 번만 푼다 */
let locks = 0;
let saved: [string, string] = ['', ''];
function lockScroll() {
  const html = document.documentElement;
  if (locks++ === 0) {
    saved = [html.style.overflow, document.body.style.overflow];
    html.classList.add('pop-open');
    html.style.overflow = 'hidden';
    document.body.style.overflow = 'hidden';
  }
}
function unlockScroll() {
  if (--locks > 0) return;
  locks = 0;
  const html = document.documentElement;
  html.classList.remove('pop-open');
  html.style.overflow = saved[0];
  document.body.style.overflow = saved[1];
}

/* ───────── 팝업 ───────── */

const WIDTH = new Map([
  ['xs', '20rem'],
  ['sm', '23.75rem'],
  ['md', '27.5rem'],
  ['lg', '38.75rem'],
  ['xl', '48.75rem'],
]);

export type ModalProps = {
  open: boolean;
  title: ReactNode;
  /** 닫기 요청(닫기 버튼 · Esc · 배경 클릭). 없으면 사람이 닫을 수 없는 팝업 */
  onClose?: () => void;
  /** false 면 onClose 가 있어도 닫기 버튼 · Esc 를 막는다(진행 · 긴급 팝업) */
  dismissible?: boolean;
  /** 배경을 클릭하면 닫는다 — 기본 꺼짐(사용자 지정 팝업 규칙) */
  closeOnBackdrop?: boolean;
  /** 폭 — xs 320 · sm 380 · md 440(기본) · lg 620 · xl 780, 또는 px 수 · CSS 값 */
  size?: 'xs' | 'sm' | 'md' | 'lg' | 'xl' | number | string;
  /** 제목 아래 한 줄 설명 */
  description?: ReactNode;
  /** 아래 오른쪽 버튼 줄 */
  actions?: ReactNode;
  /** 뒤 화면을 흐리게(px) — 화면 내용보다 팝업에 먼저 눈이 가야 할 때 */
  blur?: number;
  children?: ReactNode;
};

/**
 * 팝업 — 브라우저 기본 <dialog>.showModal(): 맨 위 층 · 초점 가두기 · 뒤 화면 비활성 · 닫으면 초점 되돌리기를 브라우저가 한다.
 * 열 때 [data-autofocus] 가 붙은 요소가 있으면 그리로 초점을 옮긴다. 내용은 열려 있을 때만 그린다(닫으면 입력이 비워진다)
 */
export function Modal({ open, title, onClose, dismissible = true, closeOnBackdrop = false, size = 'md', description, actions, blur, children }: ModalProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const descId = useId();
  const closable = dismissible && onClose !== undefined;
  const openRef = useRef(open);
  useEffect(() => {
    openRef.current = open;
  });
  usePopupRules(open, closable ? onClose : undefined);

  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    if (open && !d.open) {
      d.showModal();
      d.querySelector<HTMLElement>('[data-autofocus]')?.focus();
    }
    if (!open && d.open) d.close();
  }, [open]);

  // 배경(딤) 클릭 — 켠 팝업만 닫는다. 배경 클릭은 <dialog> 자신을 누른 것으로 온다
  const backdrop = useRef<() => void>(() => undefined);
  useEffect(() => {
    backdrop.current = () => {
      if (closeOnBackdrop && closable) onClose?.();
    };
  });
  useEffect(() => {
    const d = ref.current;
    if (!d) return;
    const onClick = (e: MouseEvent) => {
      if (e.target === d) backdrop.current();
    };
    d.addEventListener('click', onClick);
    return () => d.removeEventListener('click', onClick);
  }, []);

  const width = typeof size === 'number' ? `${size}px` : (WIDTH.get(size) ?? size);
  const style = { '--pop-w': width, '--pop-blur': blur ? `${blur}px` : '0px' } as CSSProperties;

  return (
    <dialog
      ref={ref}
      data-popup=""
      aria-labelledby={titleId}
      aria-describedby={description ? descId : undefined}
      style={style}
      // Esc 는 useEscapeLayer 가 받는다. 그래도 브라우저가 cancel 을 보내면 막는다
      onCancel={(e) => e.preventDefault()}
      // 브라우저가 강제로 닫았는데(연속 Esc 등) 아직 열려 있어야 하면 다시 연다
      onClose={() => {
        if (!openRef.current) return;
        if (closable) onClose?.();
        else ref.current?.showModal();
      }}
      className={cx(
        'm-auto max-h-[calc(100dvh-4rem)] w-[min(var(--pop-w),calc(100%-2rem))] overflow-hidden rounded-surface border border-rule bg-paper p-0 text-ink shadow-overlay',
        'backdrop:bg-scrim backdrop:backdrop-blur-(--pop-blur) open:flex open:flex-col',
      )}
    >
      {open && (
        <>
          <header className="flex shrink-0 items-start justify-between gap-4 px-6 pt-5 pb-3">
            <div className="min-w-0">
              <h2 id={titleId} className="text-headword font-semibold text-ink">
                {title}
              </h2>
              {description && (
                <p id={descId} className="mt-1 text-caption text-graphite">
                  {description}
                </p>
              )}
            </div>
            {closable && (
              <button
                type="button"
                onClick={onClose}
                aria-label="닫기"
                title="닫기"
                className="-mt-1 -mr-2 grid size-9 shrink-0 place-items-center rounded-control text-graphite hover:bg-field hover:text-ink"
              >
                <Dismiss20Regular aria-hidden="true" />
              </button>
            )}
          </header>
          <div className="min-h-0 flex-1 overflow-y-auto px-6 pb-6 text-body-sm">
            {children}
            {actions && <div className="mt-6 flex flex-wrap justify-end gap-2">{actions}</div>}
          </div>
        </>
      )}
    </dialog>
  );
}

/** 확인 팝업 — [danger] 면 확인 버튼을 빨간 바탕으로(삭제처럼 되돌릴 수 없는 일). 안전한 쪽(취소)에 처음 초점 */
export function ConfirmDialog({
  open,
  title,
  children,
  confirmText,
  cancelText = '취소',
  onConfirm,
  onCancel,
  busy,
  danger,
}: {
  open: boolean;
  title: string;
  children: ReactNode;
  confirmText: string;
  cancelText?: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
  danger?: boolean;
}) {
  return (
    <Modal
      open={open}
      title={title}
      onClose={onCancel}
      actions={
        <>
          <Button variant={danger ? 'danger' : 'primary'} onClick={onConfirm} loading={busy}>
            {confirmText}
          </Button>
          <Button variant="outline" onClick={onCancel} data-autofocus="">
            {cancelText}
          </Button>
        </>
      }
    >
      {children}
    </Modal>
  );
}

/* ───────── 팝오버 · 메뉴 ───────── */

/** 바깥을 누르면 닫기 — [active] 인 동안 [ref] 밖의 pointerdown 을 본다 */
function useOutside(active: boolean, ref: RefObject<HTMLElement | null>, close: () => void) {
  const fn = useRef(close);
  useEffect(() => {
    fn.current = close;
  });
  useEffect(() => {
    if (!active) return;
    const onDown = (e: PointerEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) fn.current();
    };
    document.addEventListener('pointerdown', onDown);
    return () => document.removeEventListener('pointerdown', onDown);
  }, [active, ref]);
}

export type TriggerProps = {
  ref: RefObject<HTMLButtonElement | null>;
  onClick: () => void;
  'aria-expanded': boolean;
  'aria-controls': string | undefined;
  'aria-haspopup': 'dialog' | 'menu';
};

const PANEL = 'absolute top-full z-30 mt-2 max-w-[calc(100vw-2rem)] rounded-surface border border-rule bg-paper text-ink shadow-overlay';

/**
 * 팝오버 — 단추 아래에 뜨는 작은 판. 바깥 클릭 · Esc 로 닫히고, Esc 면 단추로 초점이 돌아간다.
 * [trigger] 는 단추를 그리는 함수 — 받은 속성을 단추에 그대로 붙인다. 열림을 부모가 쥐려면 [open] · [onOpenChange]
 */
export function Popover({
  trigger,
  children,
  label,
  open: controlled,
  onOpenChange,
  align = 'start',
  width = 'w-72',
  className,
}: {
  trigger: (p: TriggerProps) => ReactNode;
  children: ReactNode | ((close: () => void) => ReactNode);
  label: string;
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
  align?: 'start' | 'end';
  width?: string;
  className?: string;
}) {
  const [own, setOwn] = useState(false);
  const open = controlled ?? own;
  const root = useRef<HTMLDivElement>(null);
  const btn = useRef<HTMLButtonElement>(null);
  const id = useId();
  const set = useCallback(
    (v: boolean) => {
      setOwn(v);
      onOpenChange?.(v);
    },
    [onOpenChange],
  );
  const close = useCallback(() => set(false), [set]);
  useOutside(open, root, close);
  useEscapeLayer(open, () => {
    close();
    btn.current?.focus();
  });
  return (
    <div ref={root} className={cx('relative inline-block', className)}>
      {trigger({ ref: btn, onClick: () => set(!open), 'aria-expanded': open, 'aria-controls': open ? id : undefined, 'aria-haspopup': 'dialog' })}
      {open && (
        <div id={id} role="dialog" aria-label={label} className={cx(PANEL, 'p-4', width, align === 'end' ? 'right-0' : 'left-0')}>
          {typeof children === 'function' ? children(close) : children}
        </div>
      )}
    </div>
  );
}

export type MenuItem = { label: ReactNode; onSelect: () => void; description?: ReactNode; icon?: ReactNode; danger?: boolean; disabled?: boolean };

/**
 * 드롭다운 메뉴 — 동작 목록(role=menu). 열면 첫 항목에 초점, 위아래 방향키 · Home · End 로 옮기고 Enter 로 고른다.
 * Esc 는 닫고 단추로 초점을 돌린다. Tab 은 닫는다
 */
export function DropdownMenu({
  trigger,
  items,
  label,
  align = 'start',
  width = 'w-56',
}: {
  trigger: (p: TriggerProps) => ReactNode;
  items: readonly MenuItem[];
  label: string;
  align?: 'start' | 'end';
  width?: string;
}) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const btn = useRef<HTMLButtonElement>(null);
  const refs = useRef(new Map<number, HTMLButtonElement>());
  const buttons = () => [...refs.current].sort((a, b) => a[0] - b[0]).map(([, b]) => b);
  const id = useId();
  const close = useCallback((focus: boolean) => {
    setOpen(false);
    if (focus) btn.current?.focus();
  }, []);
  useOutside(open, root, () => close(false));
  useEscapeLayer(open, () => close(true));
  useEffect(() => {
    if (open)
      buttons()
        .find((b) => !b.disabled)
        ?.focus();
  }, [open]);
  const onKey = (e: KeyboardEvent<HTMLDivElement>) => {
    const list = buttons().filter((b) => !b.disabled);
    const i = list.indexOf(document.activeElement as HTMLButtonElement);
    const next =
      e.key === 'ArrowDown' ? (i + 1) % list.length : e.key === 'ArrowUp' ? (i - 1 + list.length) % list.length : e.key === 'Home' ? 0 : e.key === 'End' ? list.length - 1 : -1;
    if (e.key === 'Tab') return close(false);
    if (next < 0) return;
    e.preventDefault();
    list.at(next)?.focus();
  };
  return (
    <div ref={root} className="relative inline-block">
      {trigger({ ref: btn, onClick: () => setOpen(!open), 'aria-expanded': open, 'aria-controls': open ? id : undefined, 'aria-haspopup': 'menu' })}
      {open && (
        <div id={id} role="menu" tabIndex={-1} aria-label={label} onKeyDown={onKey} className={cx(PANEL, 'p-1', width, align === 'end' ? 'right-0' : 'left-0')}>
          {items.map((item, i) => (
            <button
              key={i}
              ref={(el) => {
                if (el) refs.current.set(i, el);
                else refs.current.delete(i);
              }}
              type="button"
              role="menuitem"
              tabIndex={-1}
              disabled={item.disabled}
              onClick={() => {
                close(true);
                item.onSelect();
              }}
              className={cx(
                'flex w-full items-start gap-3 rounded-control px-2 py-2 text-left hover:bg-field focus-visible:bg-field disabled:pointer-events-none disabled:opacity-50',
                item.danger ? 'text-negative' : 'text-ink',
              )}
            >
              {item.icon && (
                <span aria-hidden="true" className={cx('mt-0.5 shrink-0', item.danger ? 'text-negative' : 'text-graphite')}>
                  {item.icon}
                </span>
              )}
              <span className="min-w-0">
                <span className="block text-caption font-medium">{item.label}</span>
                {item.description && <span className="block text-micro text-graphite">{item.description}</span>}
              </span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

/* ───────── 툴팁 ───────── */

/**
 * 툴팁 — 올리거나 초점이 가면 위에 짧은 설명. Esc 로 숨긴다(WCAG 1.4.13). [children] 은 초점을 받는 요소 하나 — aria-describedby 를 붙인다.
 * 아이콘 버튼의 이름은 툴팁이 아니라 aria-label 로 준다
 */
export function Tooltip({ label, children, side = 'top' }: { label: ReactNode; children: ReactElement<{ 'aria-describedby'?: string }>; side?: 'top' | 'bottom' }) {
  const id = useId();
  const [hidden, setHidden] = useState(false);
  const box = useRef<HTMLSpanElement>(null);
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    const show = () => setHidden(false);
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key === 'Escape') setHidden(true);
    };
    el.addEventListener('mouseleave', show);
    el.addEventListener('focusout', show);
    el.addEventListener('keydown', onKey);
    return () => {
      el.removeEventListener('mouseleave', show);
      el.removeEventListener('focusout', show);
      el.removeEventListener('keydown', onKey);
    };
  }, []);
  return (
    <span ref={box} className="group/tip relative inline-flex">
      {cloneElement(children, { 'aria-describedby': id })}
      <span
        role="tooltip"
        id={id}
        className={cx(
          'pointer-events-none invisible absolute left-1/2 z-40 w-max max-w-64 -translate-x-1/2 opacity-0 transition-opacity motion-reduce:transition-none',
          !hidden && 'group-focus-within/tip:visible group-focus-within/tip:opacity-100 group-hover/tip:visible group-hover/tip:opacity-100',
          side === 'top' ? 'bottom-full pb-2' : 'top-full pt-2',
        )}
      >
        <span className="block rounded-control bg-ink px-2.5 py-1.5 text-micro text-paper shadow-overlay">{label}</span>
      </span>
    </span>
  );
}
