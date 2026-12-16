'use client';
// 시스템명 · 로고 (docs/16. 화면.md §1-37) — 화면 서버가 받은 값(brandingServer.ts)을 layout 이 Providers 로 넘긴다.
// 로그인 화면과 로그인 뒤 머리글이 같이 쓴다. 설정이 없으면 기본 이름 · 'B' 표시 그대로
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { DEFAULT_BRANDING, FONT_URL, type Branding } from './brandingValue';

const BrandingContext = createContext<Branding>(DEFAULT_BRANDING);

/** 시스템명 글꼴 이름 — 이 라이브러리 안에서만 쓴다 */
const NAME_FONT = 'BackofficeBrandName';
const FORMAT: Record<string, string> = { woff2: 'woff2', woff: 'woff', ttf: 'truetype', otf: 'opentype' };

export function BrandingProvider({ value, children }: { value: Branding; children: ReactNode }) {
  const font = value.nameFont && FONT_URL.test(value.nameFont) ? value.nameFont : null;
  const format = font ? FORMAT[font.slice(font.lastIndexOf('.') + 1)] : undefined;
  return (
    <BrandingContext.Provider value={value}>
      {/* 글꼴 파일 하나가 굵기를 하나만 가져도 브라우저가 굵게 덧그리지 않게 굵기 범위를 넓게 적는다. 주소는 FONT_URL 로 걸렀다 (따옴표 · 괄호 없음) */}
      {font && format ? (
        <style href={`brand-font-${font}`} precedence="default">
          {`@font-face{font-family:'${NAME_FONT}';src:url('${font}') format('${format}');font-weight:100 900;font-display:swap}`}
        </style>
      ) : null}
      {children}
    </BrandingContext.Provider>
  );
}

export const useBranding = (): Branding => useContext(BrandingContext);

/** 시스템명 — 설정한 글자(없으면 이름 전체)에만 이름 글꼴을 입힌다. 글꼴을 못 받으면 기본 글꼴로 보인다 */
export function BrandName() {
  const { name, nameFont, nameFontText } = useBranding();
  const ref = useRef<HTMLSpanElement>(null);
  const [fit, setFit] = useState<Fit | null>(null);
  const word = nameFont ? (nameFontText ?? name) : '';
  useEffect(() => {
    const el = ref.current;
    if (!el?.parentElement) return;
    const parent = getComputedStyle(el.parentElement);
    let alive = true;
    void document.fonts
      .load(`${parent.fontWeight} 16px '${NAME_FONT}'`, word)
      .then((faces) => {
        if (alive && faces.length > 0) setFit(measureFit(word, parent));
      })
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, [word]);
  const at = word ? name.indexOf(word) : -1;
  if (at < 0) return <>{name}</>;
  return (
    // 한 덩어리로 — 머리글 · 로그인 판의 flex 간격(gap)이 글자 사이에 끼지 않게
    <span style={{ whiteSpace: 'nowrap' }}>
      {name.slice(0, at)}
      <span
        ref={ref}
        style={{
          fontFamily: `'${NAME_FONT}', var(--font-sans)`,
          ...(fit ? { fontSize: `${fit.scale}em`, verticalAlign: `${fit.raise}em` } : null),
        }}
      >
        {word}
      </span>
      <Rest text={name.slice(at + word.length)} />
    </span>
  );
}

/** 글꼴을 입힌 글자(회사명)와 뒤 글자(서비스명) 사이 간격 — 공백 한 칸 대신 이 너비로 띄운다 */
const NAME_GAP = '20px';

/** 이름 글꼴 뒤의 글자 — 앞 공백은 글자로 남기고(복사 · 화면 낭독기에 그대로) 너비만 NAME_GAP 으로 넓힌다 */
function Rest({ text }: { text: string }) {
  if (!text) return null;
  const space = /^\s+/.exec(text)?.[0] ?? '';
  return (
    <>
      <span style={{ display: 'inline-block', width: NAME_GAP }}>{space || null}</span>
      {text.slice(space.length)}
    </>
  );
}

/** 이름 글꼴을 옆 글자와 같은 높이로 — scale 은 글자 크기 배율, raise 는 올릴 높이(이 글자의 em) */
type Fit = { scale: number; raise: number };

/**
 * 글꼴마다 글자가 차지하는 높이 · 기준선 아래로 내려가는 정도가 달라 그대로 두면 한쪽이 크거나 처져 보인다.
 * 옆 글자의 글꼴(운영체제마다 다르다)과 이름 글꼴로 같은 글자를 그려 잉크 높이를 재고, 높이와 가운데를 맞춘다
 */
function measureFit(word: string, parent: CSSStyleDeclaration): Fit | null {
  const ctx = document.createElement('canvas').getContext('2d');
  if (!ctx) return null;
  const ink = (family: string) => {
    ctx.font = `${parent.fontWeight} 100px ${family}`;
    const m = ctx.measureText(word);
    return { top: m.actualBoundingBoxAscent, bottom: m.actualBoundingBoxDescent };
  };
  const base = ink(parent.fontFamily);
  const own = ink(`'${NAME_FONT}'`);
  const ownHeight = own.top + own.bottom;
  if (ownHeight <= 0 || base.top + base.bottom <= 0) return null;
  const scale = (base.top + base.bottom) / ownHeight;
  // 가운데(기준선 위 높이)를 맞춘다 — 옆 글자의 em 으로 구한 뒤 이 글자의 em 으로 바꾼다
  const raise = ((base.top - base.bottom) / 2 - ((own.top - own.bottom) * scale) / 2) / 100 / scale;
  const round = (n: number) => Math.round(n * 1000) / 1000;
  return { scale: round(scale), raise: round(raise) };
}

/** 로고 — 설정한 그림, 없거나 못 그리면 기본 'B' 표시. markClass 는 기본 표시의 크기, logoClass 는 그림의 크기 */
export function BrandLogo({ markClass, logoClass }: { markClass: string; logoClass: string }) {
  const { logo } = useBranding();
  const [broken, setBroken] = useState(false);
  if (logo && !broken) {
    // 장식 — 바로 옆에 시스템명 글자가 있다
    return <img src={logo} alt="" className={logoClass} onError={() => setBroken(true)} />;
  }
  return <DefaultMark className={markClass} />;
}

/** 기본 'B' 표시 — 파비콘(core/templates/fe/public/icon.svg.ftl)과 같은 그림. 잉크(#1d1f23) 바탕에 흰 B, 글꼴 없이 경로로 그린다 (망분리) */
const MARK_PATH =
  'M9 6.5H17.6C21 6.5 22.8 8.4 22.8 11C22.8 12.8 21.9 14.1 20.4 14.8C22.4 15.4 23.6 17 23.6 19.3C23.6 22.9 21.3 25.5 17.5 25.5H9Z M13 10V14.1H17C18.4 14.1 19.2 13.4 19.2 12.1C19.2 10.8 18.4 10 17 10Z M13 17.3V22H17.3C18.9 22 19.8 21.2 19.8 19.6C19.8 18.1 18.9 17.3 17.3 17.3Z';

function DefaultMark({ className }: { className: string }) {
  return (
    <svg className={className} viewBox="0 0 32 32" aria-hidden="true" focusable="false">
      <rect width="32" height="32" rx="6" fill="#1D1F23" />
      <path fill="#FFFFFF" fillRule="evenodd" d={MARK_PATH} />
    </svg>
  );
}
