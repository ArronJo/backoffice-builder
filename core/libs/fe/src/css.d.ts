// 화면마다 옆에 둔 CSS 모듈(`*.module.css`) — 클래스 이름을 객체로 받는다. 업무 앱의 Next 가 번들한다
declare module '*.module.css' {
  const classes: { readonly [key: string]: string };
  export default classes;
}
