'use client';
/*
 * 버튼 · 링크 — UI Pattern Atlas 사이트 틀 버튼(src/shared/ui/primitives/Button.tsx · textLink.ts)을 옮겼다.
 * 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
 * 더한 것: 크기 두 단계(sm 32px · md 36px), outline · danger · dangerOutline, 진행 중(loading), 앞뒤 아이콘, 링크로 그리기(href)
 */
import Link from 'next/link';
import type { AnchorHTMLAttributes, ButtonHTMLAttributes, ReactNode } from 'react';
import { cx } from './cx';
import { Spinner } from './feedback';

export type ButtonVariant = 'primary' | 'quiet' | 'outline' | 'danger' | 'dangerOutline' | 'icon';

const VARIANT = new Map<ButtonVariant, string>([
  /** 화면의 주 동작 하나 — ink 바탕 · paper 글자 */
  ['primary', 'bg-ink text-paper hover:bg-ink/85'],
  /** 도구 줄 동작 — graphite 글자, 올리면 field 바탕 */
  ['quiet', 'text-graphite hover:bg-field hover:text-ink aria-pressed:text-ink'],
  /** 테두리 버튼 — 사이트의 '페이지 복사' 버튼 (rule-strong 테두리 · graphite 글자) */
  ['outline', 'border border-rule-strong text-graphite hover:bg-field hover:text-ink'],
  /** 되돌릴 수 없는 일(삭제 등)의 확인 */
  ['danger', 'bg-negative text-paper hover:bg-negative/85'],
  /** 표 안의 삭제처럼 덜 강한 위험 동작 */
  ['dangerOutline', 'border border-negative/50 text-negative hover:bg-negative/10'],
  /** 아이콘만 있는 네모 버튼 — aria-label 을 꼭 준다 */
  ['icon', 'justify-center text-graphite hover:bg-field hover:text-ink'],
]);

export type ButtonSize = 'sm' | 'md';

function boxOf(variant: ButtonVariant, size: ButtonSize): string {
  const sm = size === 'sm';
  if (variant === 'icon') return sm ? 'size-8' : 'size-9';
  if (variant === 'quiet') return sm ? 'h-8 px-2' : 'h-9 px-3';
  return sm ? 'h-8 px-3' : 'h-9 px-4';
}

/** 버튼 모양 클래스 — 링크 등 다른 요소를 버튼처럼 보이게 할 때도 쓴다 */
export function buttonClassName(variant: ButtonVariant = 'outline', size: ButtonSize = 'md', fullWidth = false): string {
  return cx(
    'inline-flex shrink-0 items-center justify-center gap-1.5 rounded-control text-caption font-medium whitespace-nowrap transition-colors select-none',
    'disabled:pointer-events-none disabled:opacity-50 aria-disabled:pointer-events-none aria-disabled:opacity-50 motion-reduce:transition-none',
    boxOf(variant, size),
    VARIANT.get(variant),
    fullWidth && 'w-full',
  );
}

type Common = {
  variant?: ButtonVariant;
  size?: ButtonSize;
  /** 진행 중 — 돌아가는 표시를 띄우고 누를 수 없게 한다 */
  loading?: boolean;
  leftIcon?: ReactNode;
  rightIcon?: ReactNode;
  fullWidth?: boolean;
  children?: ReactNode;
};
export type ButtonProps = Common & ButtonHTMLAttributes<HTMLButtonElement> & { href?: undefined };
export type LinkButtonProps = Common & Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'> & { href: string };

/**
 * 버튼 — 기본은 테두리(outline) · 36px. href 를 주면 같은 모양의 링크(next/link)로 그린다.
 * 아이콘은 20px(@fluentui/react-icons *20Regular)을 leftIcon · rightIcon 으로 준다
 */
export function Button(props: ButtonProps | LinkButtonProps) {
  const { variant = 'outline', size = 'md', loading, leftIcon, rightIcon, fullWidth, className, children, ...rest } = props;
  const cls = cx(buttonClassName(variant, size, fullWidth), className);
  const inner = (
    <>
      {loading ? <Spinner size="sm" label={null} /> : leftIcon}
      {children}
      {rightIcon}
    </>
  );
  if (typeof rest.href === 'string') {
    const { href, ...a } = rest as Omit<LinkButtonProps, keyof Common | 'className'>;
    return (
      <Link href={href} className={cls} aria-busy={loading || undefined} {...a}>
        {inner}
      </Link>
    );
  }
  const { type = 'button', disabled, ...b } = rest as Omit<ButtonProps, keyof Common | 'className'>;
  return (
    <button type={type} className={cls} disabled={disabled || loading} aria-busy={loading || undefined} {...b}>
      {inner}
    </button>
  );
}

/** 아이콘만 있는 버튼 — [label] 이 화면 낭독기 이름이자 툴팁(title)이다. 이름은 '클릭하시면 무엇을 하는지' 로 쓴다 */
export function IconButton({
  label,
  size = 'md',
  children,
  className,
  ...rest
}: Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label'> & { label: string; size?: ButtonSize; children: ReactNode }) {
  return (
    <button type="button" aria-label={label} title={label} className={cx(buttonClassName('icon', size), className)} {...rest}>
      {children}
    </button>
  );
}

/** 본문 속 링크 — ink 글자, 옅은 밑줄이 올리면 진해진다 (DESIGN.md → Links) */
export const textLinkClassName = 'text-ink underline decoration-rule-strong underline-offset-4 hover:decoration-ink';
/** 틀(머리글 · 메뉴) 링크 — graphite, 올리면 ink, 밑줄 없음 */
export const navLinkClassName = 'text-graphite hover:text-ink';

/**
 * 글자 링크 — 안쪽 주소는 next/link, [external] 이면 새 창(target=_blank rel=noopener).
 * [nav] 면 밑줄 없는 틀 링크 모양
 */
export function TextLink({
  href,
  external,
  nav,
  className,
  children,
  ...rest
}: Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'> & { href: string; external?: boolean; nav?: boolean; children: ReactNode }) {
  const cls = cx(nav ? navLinkClassName : textLinkClassName, className);
  if (external)
    return (
      <a href={href} target="_blank" rel="noopener noreferrer" className={cls} {...rest}>
        {children}
      </a>
    );
  return (
    <Link href={href} className={cls} {...rest}>
      {children}
    </Link>
  );
}

/** 글자 링크처럼 보이는 버튼 — 주소 없이 동작만 할 때 (예: '회원 가입' 팝업 열기) */
export function LinkButton({ className, children, ...rest }: ButtonHTMLAttributes<HTMLButtonElement> & { children: ReactNode }) {
  return (
    <button type="button" className={cx(textLinkClassName, 'cursor-pointer text-caption', className)} {...rest}>
      {children}
    </button>
  );
}
