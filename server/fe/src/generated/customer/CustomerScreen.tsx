// 생성된 파일 — 고치지 말 것, 정의: definitions/customer.yaml (docs/14. 빌더 구조.md §3-3)
'use client';
import { CrudScreen, type ScreenSpec } from '@backoffice/fe';

/** 고객 관리 화면의 모양 — 칸 · 검색 조건 · 목록 칸 (정의 파일에서) */
export const customerSpec: ScreenSpec = {
  id: 'customer',
  name: '고객 관리',
  features: ['list', 'detail', 'create', 'update', 'delete', 'download'],
  approval: ['delete'],
  hasPii: true,
  attachments: false,
  fields: [
    { name: 'name', label: '이름', type: 'string', required: true, maxLength: 50, pii: 'NAME_KO', list: true, search: false },
    { name: 'rrn', label: '주민등록번호', type: 'string', required: false, maxLength: 200, pii: 'RRN', list: true, search: false },
    { name: 'phone', label: '휴대폰', type: 'string', required: false, maxLength: 200, pii: 'PHONE', list: false, search: false },
    { name: 'grade', label: '등급', type: 'string', required: false, maxLength: 10, pii: null, list: true, search: true },
    { name: 'joinedOn', label: '가입일', type: 'date', required: false, maxLength: 0, pii: null, list: true, search: false },
    { name: 'vip', label: 'VIP', type: 'boolean', required: false, maxLength: 0, pii: null, list: false, search: false },
    { name: 'limitAmount', label: '한도', type: 'decimal', required: false, maxLength: 0, pii: null, list: false, search: false },
  ],
};

export function CustomerScreen() {
  return <CrudScreen spec={customerSpec} />;
}
