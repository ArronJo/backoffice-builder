'use client';
// 고객 관리 화면 — 확장 파일. 빌더가 한 번만 만든다 (docs/14. 빌더 구조.md §3-1 · §3-2). 생성 화면을 감싸 필요한 것만 더한다
import { CustomerScreen } from '../../generated/customer/CustomerScreen';

export function CustomerPage() {
  return <CustomerScreen />;
}
