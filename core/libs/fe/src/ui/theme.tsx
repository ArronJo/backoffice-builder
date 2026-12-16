'use client';
/*
 * 화면 모드(라이트 · 다크) — UI Pattern Atlas 사이트(src/features/switch-theme)의 useTheme · ThemeToggle 을 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * OS 설정을 따르다가 머리글 버튼으로 바꾸면 그 선택을 브라우저에 기억한다. 첫 그림 전 적용은 themeScript.ts(layout 인라인 스크립트)가 한다.
 * 바꾼 점: 지금 모드를 <html data-theme> 에서 읽는다(서버 그림과 어긋나지 않게 useSyncExternalStore)
 */
import { useSyncExternalStore } from 'react';
import { THEME_STORAGE_KEY } from '../themeScript';
import { cx } from './cx';

export type ThemePreference = 'system' | 'light' | 'dark';
export type ResolvedTheme = 'light' | 'dark';
const DARK_QUERY = '(prefers-color-scheme: dark)';

function readPreference(): ThemePreference {
  try {
    const s = window.localStorage.getItem(THEME_STORAGE_KEY);
    if (s === 'light' || s === 'dark' || s === 'system') return s;
  } catch {
    // 저장소를 막아 두었으면 OS 설정을 따른다
  }
  return 'system';
}

function apply(resolved: ResolvedTheme) {
  const html = document.documentElement;
  if (html.dataset.theme !== resolved) html.dataset.theme = resolved;
}

function resolve(p: ThemePreference): ResolvedTheme {
  return p === 'system' ? (window.matchMedia(DARK_QUERY).matches ? 'dark' : 'light') : p;
}

/** <html data-theme> · OS 설정 변화를 지켜본다 — OS 설정을 따르는 중이면 OS 가 바뀔 때 함께 바꾼다 */
function subscribe(onChange: () => void) {
  const html = document.documentElement;
  const mo = new MutationObserver(onChange);
  mo.observe(html, { attributes: true, attributeFilter: ['data-theme'] });
  const mq = window.matchMedia(DARK_QUERY);
  const onSystem = () => {
    if (readPreference() === 'system') apply(resolve('system'));
  };
  mq.addEventListener('change', onSystem);
  return () => {
    mo.disconnect();
    mq.removeEventListener('change', onSystem);
  };
}

const snapshot = (): ResolvedTheme => (document.documentElement.dataset.theme === 'dark' ? 'dark' : 'light');
const serverSnapshot = (): ResolvedTheme => 'light';

/** 지금 화면 모드와 바꾸기. [toggle] 은 보이는 것의 반대로 바꾸고 기억한다 */
export function useTheme(): { resolved: ResolvedTheme; setPreference: (p: ThemePreference) => void; toggle: () => void } {
  const resolved = useSyncExternalStore(subscribe, snapshot, serverSnapshot);
  const setPreference = (p: ThemePreference) => {
    try {
      window.localStorage.setItem(THEME_STORAGE_KEY, p);
    } catch {
      // 기억하지 못해도 이번 방문에는 적용된다
    }
    apply(resolve(p));
  };
  return { resolved, setPreference, toggle: () => setPreference(resolved === 'dark' ? 'light' : 'dark') };
}

/** 화면 모드 감시자 — OS 설정이 바뀌면 따라 바꾼다. Providers 에 둔다. 그리는 것은 없다 */
export function ThemeBridge() {
  useTheme();
  return null;
}

/**
 * 화면 모드 버튼 — 아이콘은 지금 모드(해 · 달), 이름은 클릭하시면 무엇이 되는지. 사이트와 같은 20px 아이콘(currentColor)
 */
export function ThemeToggle({ className }: { className?: string }) {
  const { resolved, toggle } = useTheme();
  const label = resolved === 'dark' ? '라이트 모드로 바꾸기' : '다크 모드로 바꾸기';
  return (
    <button
      type="button"
      onClick={toggle}
      aria-label={label}
      title={label}
      className={cx('inline-flex size-9 shrink-0 items-center justify-center rounded-control text-graphite hover:bg-field hover:text-ink', className)}
    >
      <svg viewBox="0 0 20 20" fill="currentColor" aria-hidden="true" className="size-5">
        {resolved === 'dark' ? (
          <path d="M8.5 2.6a1 1 0 0 1 .2 1.1A6 6 0 0 0 16.3 11a1 1 0 0 1 1.3 1.3A8 8 0 1 1 7.4 2.4a1 1 0 0 1 1.1.2Z" />
        ) : (
          <path d="M10 2a1 1 0 0 1 1 1v1a1 1 0 1 1-2 0V3a1 1 0 0 1 1-1Zm0 5a3 3 0 1 0 0 6 3 3 0 0 0 0-6Zm-7 2a1 1 0 1 0 0 2h1a1 1 0 1 0 0-2H3Zm13 0a1 1 0 1 0 0 2h1a1 1 0 1 0 0-2h-1Zm-6 6a1 1 0 0 1 1 1v1a1 1 0 1 1-2 0v-1a1 1 0 0 1 1-1ZM4.6 4.6a1 1 0 0 1 1.4 0l.7.7a1 1 0 0 1-1.4 1.4l-.7-.7a1 1 0 0 1 0-1.4Zm9.4 9.4a1 1 0 0 1 1.4 0l.7.7a1 1 0 0 1-1.4 1.4l-.7-.7a1 1 0 0 1 0-1.4Zm1.4-9.4a1 1 0 0 1 0 1.4l-.7.7a1 1 0 1 1-1.4-1.4l.7-.7a1 1 0 0 1 1.4 0ZM6 14a1 1 0 0 1 0 1.4l-.7.7a1 1 0 0 1-1.4-1.4l.7-.7A1 1 0 0 1 6 14Z" />
        )}
      </svg>
    </button>
  );
}
