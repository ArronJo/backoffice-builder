// 생성된 파일 — 고치지 말 것, 정의: definitions/board.yaml (docs/14. 빌더 구조.md §3-3)
'use client';
import { CrudScreen, type ScreenSpec } from '@backoffice/fe';

/** 게시판 화면의 모양 — 칸 · 검색 조건 · 목록 칸 (정의 파일에서) */
export const boardSpec: ScreenSpec = {
  id: 'board',
  name: '게시판',
  features: ['list', 'detail', 'create', 'update', 'delete'],
  approval: [],
  hasPii: false,
  attachments: true,
  fields: [
    { name: 'title', label: '제목', type: 'string', required: true, maxLength: 100, pii: null, list: true, search: true },
    { name: 'content', label: '내용', type: 'richtext', required: true, maxLength: 0, pii: null, list: false, search: false },
  ],
};

export function BoardScreen() {
  return <CrudScreen spec={boardSpec} />;
}
