'use client';
// ${d.menuName} 화면 — 확장 파일. 빌더가 한 번만 만든다 (docs/14. 빌더 구조.md §3-1 · §3-2). 생성 화면을 감싸 필요한 것만 더한다
import { ${d.entity}Screen } from '../../generated/${d.menuId}/${d.entity}Screen';

export function ${d.entity}Page() {
  return <${d.entity}Screen />;
}
