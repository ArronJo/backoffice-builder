// 화면 모드(라이트 · 다크) 첫 그림 전 적용 — 업무 앱 layout 의 <head> 안 인라인 스크립트로 넣는다 ('@backoffice/fe/theme-script').
// UI Pattern Atlas 사이트 index.html 의 스크립트와 같은 방식이다 (https://github.com/ydj515/ui-pattern-atlas, 커밋 8e896a3, MIT — THIRD_PARTY/ui-pattern-atlas.LICENSE).
// 'use client' 가 없는 파일이어야 서버 컴포넌트(layout)가 문자열 값을 그대로 읽는다.
//
// 저장된 선택(system · light · dark)과 OS 설정으로 <html data-theme> 를 붙인다.

/** 고른 화면 모드를 저장하는 열쇠 — ui/theme.tsx 의 useTheme 과 같다 */
export const THEME_STORAGE_KEY = 'backoffice:theme';

export const themeInitScript = `(function(){try{var d=document.documentElement,p='system';try{var s=localStorage.getItem('${THEME_STORAGE_KEY}');if(s==='light'||s==='dark'||s==='system')p=s;}catch(e){}d.dataset.theme=p==='dark'||(p!=='light'&&window.matchMedia('(prefers-color-scheme: dark)').matches)?'dark':'light';}catch(e){}})();`;
