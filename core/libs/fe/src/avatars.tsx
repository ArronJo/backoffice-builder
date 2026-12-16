'use client';
// 아바타 — 고를 수 있는 값은 서버가 정해 대시보드 응답(avatars)으로 준다 (docs/16. 화면.md §1-6)
// 색 이름(navy · teal …)은 서버가 정한 값 이름이다 — 처음 Fluent Avatar 의 색 이름을 따랐고, 저장된 값이라 그대로 둔다. 실제 색은 아래 SWATCH 가 정한다.
// `po-` 는 primary-owner 전용 그림이다
import type { CSSProperties } from 'react';
import { PRIMARY_OWNER_AVATARS } from './avatarImages';

type Color = string;

/** 색 이름 → 실제 색. 바탕은 이 색을 옅게(paper 위에 섞는다 — 다크에서도 같은 느낌), 글자는 이 색으로 그린다 */
const SWATCH = new Map<string, string>([
  ['navy', '#0027B4'],
  ['teal', '#038387'],
  ['forest', '#498205'],
  ['pumpkin', '#CA5010'],
  ['cranberry', '#C50F1F'],
  ['purple', '#5C2E91'],
  ['steel', '#005B70'],
  ['gold', '#C19C00'],
  ['brown', '#8E562E'],
  ['pink', '#E43BA6'],
  ['peach', '#FF8C00'],
  ['mink', '#5D5A58'],
  ['platinum', '#69797E'],
  ['marigold', '#EAA300'],
  ['beige', '#7A7574'],
  ['lilac', '#B146C2'],
  ['light-teal', '#00B7C3'],
  ['brass', '#986F0B'],
  ['seafoam', '#00CC6A'],
  ['royal-blue', '#004E8C'],
  ['grape', '#881798'],
  ['cornflower', '#4F6BED'],
  ['red', '#D13438'],
  ['blue', '#0078D4'],
  ['dark-green', '#0B6A0B'],
  ['anchor', '#394146'],
  ['magenta', '#BF0077'],
]);

const IMAGES = new Map(Object.entries(PRIMARY_OWNER_AVATARS));

/**
 * 동물 · 사물 아바타 — 이모지와 바탕색. 누구나 고른다. 고를 수 있는 목록은 서버(Avatars)가 정하고, 여기는 그리는 법만 안다.
 * 이모지는 운영체제에 들어 있는 글꼴로 그린다 — 그림 파일 · 외부 글꼴을 받지 않는다(망분리). 모양은 운영체제마다 조금 다르다
 */
const PICTURES = new Map<string, { emoji: string; color: Color }>([
  ['animal-cat', { emoji: '🐱', color: 'pumpkin' }],
  ['animal-dog', { emoji: '🐶', color: 'brown' }],
  ['animal-rabbit', { emoji: '🐰', color: 'pink' }],
  ['animal-turtle', { emoji: '🐢', color: 'forest' }],
  ['animal-paw', { emoji: '🐾', color: 'navy' }],
  ['animal-fox', { emoji: '🦊', color: 'peach' }],
  ['animal-bear', { emoji: '🐻', color: 'mink' }],
  ['animal-panda', { emoji: '🐼', color: 'platinum' }],
  ['animal-koala', { emoji: '🐨', color: 'steel' }],
  ['animal-tiger', { emoji: '🐯', color: 'marigold' }],
  ['animal-lion', { emoji: '🦁', color: 'gold' }],
  ['animal-cow', { emoji: '🐮', color: 'beige' }],
  ['animal-pig', { emoji: '🐷', color: 'lilac' }],
  ['animal-frog', { emoji: '🐸', color: 'light-teal' }],
  ['animal-monkey', { emoji: '🐵', color: 'brass' }],
  ['animal-chick', { emoji: '🐤', color: 'seafoam' }],
  ['animal-penguin', { emoji: '🐧', color: 'royal-blue' }],
  ['animal-owl', { emoji: '🦉', color: 'grape' }],
  ['animal-whale', { emoji: '🐳', color: 'cornflower' }],
  ['animal-hamster', { emoji: '🐹', color: 'cranberry' }],
  ['object-rocket', { emoji: '🚀', color: 'navy' }],
  ['object-star', { emoji: '⭐', color: 'gold' }],
  ['object-bulb', { emoji: '💡', color: 'marigold' }],
  ['object-books', { emoji: '📚', color: 'teal' }],
  ['object-coffee', { emoji: '☕', color: 'brown' }],
  ['object-camera', { emoji: '📷', color: 'steel' }],
  ['object-guitar', { emoji: '🎸', color: 'cranberry' }],
  ['object-airplane', { emoji: '✈️', color: 'cornflower' }],
  ['object-car', { emoji: '🚗', color: 'red' }],
  ['object-bicycle', { emoji: '🚲', color: 'forest' }],
  ['object-globe', { emoji: '🌏', color: 'blue' }],
  ['object-trophy', { emoji: '🏆', color: 'brass' }],
  ['object-gift', { emoji: '🎁', color: 'pink' }],
  ['object-umbrella', { emoji: '☂️', color: 'purple' }],
  ['object-key', { emoji: '🔑', color: 'platinum' }],
  ['object-clover', { emoji: '🍀', color: 'dark-green' }],
  ['object-sun', { emoji: '☀️', color: 'peach' }],
  ['object-moon', { emoji: '🌙', color: 'anchor' }],
  ['object-gem', { emoji: '💎', color: 'light-teal' }],
  ['object-balloon', { emoji: '🎈', color: 'magenta' }],
]);

export function isAnimalAvatar(avatar: string): boolean {
  return avatar.startsWith('animal-') && PICTURES.has(avatar);
}

export function isObjectAvatar(avatar: string): boolean {
  return avatar.startsWith('object-') && PICTURES.has(avatar);
}

export function isPrimaryOwnerAvatar(avatar: string): boolean {
  return IMAGES.has(avatar);
}

/** ID 로 정해지는 자동 색 — 같은 ID 는 늘 같은 색 */
function autoColor(loginId: string): string {
  const names = [...SWATCH.keys()];
  let h = 0;
  for (const ch of loginId) h = (h * 31 + (ch.codePointAt(0) ?? 0)) >>> 0;
  return SWATCH.get(names[h % names.length] ?? 'navy') ?? '#0027B4';
}

/** 둥근 틀 — rule 테두리 한 줄(그림자 없음). 크기는 px */
function frame(size: number, color?: string): CSSProperties {
  return {
    width: size,
    height: size,
    fontSize: Math.round(size * 0.42),
    ...(color ? { color, backgroundColor: `color-mix(in srgb, ${color} 16%, var(--color-paper))` } : null),
  };
}

const FRAME = 'inline-grid shrink-0 place-items-center overflow-hidden rounded-full border border-rule bg-field leading-none font-semibold select-none';

/** 내 아바타 — 고른 것이 없으면 ID 첫 글자 + 자동 색(ID 로 정해진다). [size] 는 px. 장식이다 — 옆에 ID 글자가 있다 */
export function UserAvatar({ loginId, avatar, size }: { loginId: string; avatar: string | null | undefined; size: number }) {
  const image = avatar ? IMAGES.get(avatar) : undefined;
  if (image)
    return (
      <span aria-hidden="true" className={FRAME} style={frame(size)}>
        <img src={image} alt="" className="size-full object-cover" />
      </span>
    );
  const picture = avatar ? PICTURES.get(avatar) : undefined;
  if (picture)
    return (
      <span aria-hidden="true" className={FRAME} style={frame(size, SWATCH.get(picture.color))}>
        {/* 이모지 — 글자보다 조금 크게 */}
        <span className="text-[1.25em] leading-none">{picture.emoji}</span>
      </span>
    );
  const swatch = (avatar ? SWATCH.get(avatar) : undefined) ?? autoColor(loginId);
  return (
    <span aria-hidden="true" className={FRAME} style={frame(size, swatch)}>
      {(Array.from(loginId.trim())[0] ?? '?').toUpperCase()}
    </span>
  );
}
