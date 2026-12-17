#!/usr/bin/env node
// 샘플 데이터를 넣는다 — 고객 관리 · 게시판 · BO 공지 · 서비스 공지 · 서비스 차단(먼 미래 예약) · 사용자(잠김 상태별). 설명: scripts/00. README.md 10번
// 떠 있는 서버의 API 로 넣는다 — 화면과 같은 로그인(ML-KEM-1024 봉투) · 같은 검증 · 같은 암호화를 거치고, 넣은 기록은 감사 로그에 남는다.
// DB 를 직접 만지지 않는다. 비밀번호는 실행할 때 화면에 보이지 않게 묻는다 — 인자 · 환경변수로 받지 않는다.
// 고객의 개인정보는 실제 사람과 겹치지 않는 가짜 값이다: 주민등록번호는 있을 수 없는 13월, 휴대폰은 010-0000 국번.
// 사용: node scripts/data/seed-sample.mjs [--url http://127.0.0.1:3200] [--only customer,board,bo-notice,service-notice,service-block,users]
// 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const SETS = ['customer', 'board', 'bo-notice', 'service-notice', 'service-block', 'users'];
const GAP_MS = 150; // 서버는 100ms 안의 같은 요청을 거절한다 (docs/02. API 규칙.md §4-4)

function usage() {
  console.log(`사용법: node scripts/data/seed-sample.mjs [--url <화면 주소>] [--only <묶음,…>]
  --url   기본 http://127.0.0.1:3200 (화면 서버 — /api 를 업무 서버로 넘긴다)
  --only  넣을 묶음만 — ${SETS.join(' · ')} (기본: 전부)
넣기 전에 ID · 비밀번호를 묻고, 무엇을 몇 건 넣을지 보여 준 뒤 한 번 더 확인합니다.`);
}

function fail(msg, hint) {
  console.error(`[seed] 오류: ${msg}`);
  console.error(`[seed] 대안: ${hint}`);
  process.exit(1);
}

// ---- 인자 ----
let url = 'http://127.0.0.1:3200';
let only = SETS;
const args = process.argv.slice(2);
for (let i = 0; i < args.length; i++) {
  const a = args[i];
  if (a === '-h' || a === '--help' || a === 'help') {
    usage();
    process.exit(0);
  } else if (a === '--url' && args[i + 1]) url = args[++i].replace(/\/+$/, '');
  else if (a === '--only' && args[i + 1]) {
    only = args[++i].split(',').map((s) => s.trim());
    const bad = only.filter((s) => !SETS.includes(s));
    if (bad.length) {
      console.error(`알 수 없는 묶음: ${bad.join(', ')}`);
      usage();
      process.exit(2);
    }
  } else {
    console.error(`알 수 없는 인자: ${a}`);
    usage();
    process.exit(2);
  }
}

// ---- 봉투 — 화면(core/libs/fe/src/crypto.ts)과 같은 방식: ML-KEM-1024 로 감싼 비밀값을 AES-256-GCM 키로, AAD = API 경로 ----
const KEM = join(ROOT, 'server/fe/node_modules/@noble/post-quantum/ml-kem.js');
if (!existsSync(KEM)) fail('@noble/post-quantum 이 설치되어 있지 않습니다', '(cd server/fe && npm install --no-audit --no-fund) 를 먼저 실행하세요');
const { ml_kem1024 } = await import(pathToFileURL(KEM).href);
const b64u = (bytes) => Buffer.from(bytes).toString('base64url');

async function seal(ek64, aad, plain) {
  const { cipherText, sharedSecret } = ml_kem1024.encapsulate(new Uint8Array(Buffer.from(ek64, 'base64url')));
  try {
    const key = await crypto.subtle.importKey('raw', sharedSecret, { name: 'AES-GCM' }, false, ['encrypt']);
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const enc = new TextEncoder();
    const data = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: enc.encode(aad), tagLength: 128 }, key, enc.encode(plain));
    return { kem: b64u(cipherText), iv: b64u(iv), data: b64u(new Uint8Array(data)) };
  } finally {
    sharedSecret.fill(0);
  }
}

// ---- API ----
let cookie = '';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function api(path, body = {}) {
  await sleep(GAP_MS);
  let res;
  try {
    res = await fetch(url + path, { method: 'POST', headers: { 'Content-Type': 'application/json', ...(cookie ? { Cookie: cookie } : {}) }, body: JSON.stringify(body) });
  } catch {
    fail(`서버에 닿지 않습니다: ${url}`, 'server/bin/be-ctl.sh status · server/bin/fe-ctl.sh status 로 서버가 떠 있는지 확인하세요');
  }
  // 세션 쿠키 — 설정에 따라 __Host-sid 또는 sid (docs/03. 로그인.md §6-11-1)
  for (const c of res.headers.getSetCookie()) {
    const pair = c.split(';')[0];
    if (/^(__Host-sid|sid)=/.test(pair)) cookie = pair.endsWith('=') ? '' : pair;
  }
  const text = await res.text();
  let json = {};
  try {
    json = JSON.parse(text);
  } catch {
    // 본문이 JSON 이 아니면 비워 둔다
  }
  return { status: res.status, json };
}

// ---- 입력 ----
function ask(q, hidden = false) {
  return new Promise((resolve) => {
    const rl = createInterface({ input: process.stdin, output: process.stdout, terminal: true });
    if (hidden) {
      // 친 글자를 화면에 찍지 않는다
      rl._writeToOutput = (s) => {
        if (s.includes(q)) process.stdout.write(q);
      };
    }
    rl.question(q, (a) => {
      rl.close();
      if (hidden) process.stdout.write('\n');
      resolve(a);
    });
  });
}

// ---- 샘플 ----
const t = (s, marks) => (marks ? { type: 'text', text: s, marks } : { type: 'text', text: s });
const p = (...c) => ({ type: 'paragraph', content: c });
const h = (l, s) => ({ type: 'heading', attrs: { level: l }, content: [t(s)] });
const list = (kind, items) => ({ type: kind, content: items.map((s) => ({ type: 'listItem', content: [p(t(s))] })) });
const table = (rows) => ({ type: 'table', content: rows.map((r, i) => ({ type: 'tableRow', content: r.map((s) => ({ type: i === 0 ? 'tableHeader' : 'tableCell', content: [p(t(s))] })) })) });
const doc = (...c) => JSON.stringify({ type: 'doc', content: c });
const bold = [{ type: 'bold' }];

const people = [
  ['김민준', 'VIP', '2021-03-15', true, '50000000'],
  ['이서연', 'GOLD', '2022-07-01', false, '30000000'],
  ['박도윤', 'SILVER', '2023-01-20', false, '10000000'],
  ['최지우', 'GOLD', '2020-11-05', true, '45000000'],
  ['정하준', 'BRONZE', '2024-02-28', false, '5000000'],
  ['강서윤', 'SILVER', '2023-09-12', false, '12000000'],
  ['조예준', 'VIP', '2019-06-30', true, '80000000'],
  ['윤지민', 'BRONZE', '2025-04-18', false, '3000000'],
  ['장시우', 'GOLD', '2022-12-24', false, '28000000'],
  ['임하은', 'SILVER', '2024-08-09', false, '15000000'],
  ['한주원', 'BRONZE', '2025-10-01', false, '2000000'],
  ['오수아', 'GOLD', '2021-05-21', true, '35000000'],
];
const customers = people.map(([name, grade, joinedOn, vip, limitAmount], i) => {
  const n = String(i + 1).padStart(2, '0');
  // 있을 수 없는 13월 · 010-0000 국번 — 실제 사람과 겹치지 않는다
  return { name, rrn: `9${i % 9}13${n}-${i % 2 ? 2 : 1}0000${n}`, phone: `010-0000-00${n}`, grade, joinedOn, vip, limitAmount };
});

const boards = [
  ['12월 정기 점검 일정 안내', doc(h(2, '점검 일정'), p(t('12월 정기 점검을 아래와 같이 진행합니다.')), table([['구분', '일시', '영향'], ['1차', '12-06(토) 02:00 ~ 04:00', '조회 지연'], ['2차', '12-20(토) 02:00 ~ 05:00', '전체 중단']]), p(t('점검 중에는 저장하지 마세요.', bold)))],
  ['고객 정보 조회 시 유의 사항', doc(p(t('개인정보 원문 보기는 결재가 필요합니다.')), list('orderedList', ['개인정보 권한 관리에서 요청합니다.', '결재자가 승인하면 정해진 시간 동안 원문을 볼 수 있습니다.', '조회 기록은 모두 감사 로그에 남습니다.']))],
  ['신규 입사자 계정 발급 절차', doc(h(3, '준비물'), list('bulletList', ['사번', '부서 코드', '이메일']), h(3, '절차'), p(t('owner 에게 요청하면 임시 비밀번호가 발급됩니다. 첫 로그인 때 반드시 바꿔야 합니다.')))],
  ['연말 업무 마감 일정 공유', doc(p(t('부서별 마감 일정을 공유드립니다.')), table([['부서', '마감일'], ['영업', '12-24'], ['지원', '12-26'], ['정산', '12-30']]))],
  ['자주 묻는 질문 — 로그인이 안 될 때', doc(h(2, '확인할 것'), list('bulletList', ['ID 대소문자는 구분하지 않습니다.', '비밀번호 5회 틀리면 잠깁니다 — owner 에게 해제를 요청하세요.', '다른 곳에서 로그인하면 이전 화면은 자동으로 로그아웃됩니다.']), { type: 'blockquote', content: [p(t('같은 브라우저의 여러 탭은 하나의 세션입니다.'))] })],
  ['사내 보안 교육 이수 안내', doc(p(t('모든 직원은 12월 15일까지 보안 교육을 이수해야 합니다.')), p(t('미이수자는 '), t('1월부터 시스템 접근이 제한', bold), t('될 수 있습니다.')))],
  ['게시판 사용 규칙', doc(list('orderedList', ['업무와 관련된 글만 올립니다.', '개인정보(주민등록번호 · 연락처)를 본문에 적지 않습니다.', '첨부파일은 30MB 까지 올릴 수 있습니다.']))],
  ['테스트 글입니다', doc(p(t('목록 · 상세 화면이 어떻게 보이는지 확인하는 글입니다.')))],
].map(([title, content]) => ({ title, content }));

const notice = (kind, title, content, extra = {}) => ({ kind, status: 'PUBLISHED', title, content, popup: 'SHOW', channels: 'ALL', listed: 'SHOW', ...extra });
const boNotices = [
  notice('URGENT', '[긴급] 개인정보 조회 권한 재점검', doc(p(t('이번 주 금요일까지 부서별 개인정보 조회 권한을 다시 확인해 주세요.')), p(t('권한이 필요 없는 계정은 owner 에게 회수를 요청하세요.', bold)))),
  notice('NORMAL', 'BO 사용 안내 — 결재 메뉴가 생겼습니다', doc(p(t('머리글의 결재 메뉴에서 내게 온 결재와 최근 처리 내역을 볼 수 있습니다.')), list('bulletList', ['대기 건수는 메뉴 이름 옆에 표시됩니다.', 'IP 차단 요청 확인도 이곳에서 합니다(owner 이상).']))),
];
const serviceNotices = [
  notice('NORMAL', '앱 업데이트 안내 (3.2.0)', doc(h(2, '바뀐 점'), list('bulletList', ['보험료 납입 내역 화면을 새로 만들었습니다.', '알림 설정을 한곳에 모았습니다.'])), { channels: 'ANDROID,IOS' }),
  notice('URGENT', '[긴급] 사칭 문자 주의 안내', doc(p(t('당사를 사칭한 문자가 발송되고 있습니다. 문자 속 링크를 누르지 마세요.', bold)), p(t('당사는 문자로 비밀번호 · 인증번호를 묻지 않습니다.')))),
];
const serviceBlocks = [
  // 먼 미래 예약 — 지금 서비스를 막지 않는다
  { title: '정기 시스템 점검 (예약 샘플)', content: doc(h(2, '서비스 점검 안내'), p(t('더 안정적인 서비스를 위해 점검을 진행합니다.')), p(t('점검 시간에는 서비스를 이용하실 수 없습니다.'))), startAt: '2099-12-31T02:00', endAt: '2099-12-31T06:00' },
];

// 사용자 — 계정 상태 배지 확인용 (docs/06. 사용자 관리.md §2-1 · §2-1-1). ID 는 금지 ID(sample + 숫자)에 걸리지 않게 sample 뒤에 글자를 붙인다.
// lock: ADMIN 은 관리자 잠금 API, FAILED 는 틀린 비밀번호 5회 로그인으로 만든다.
// 장기 미사용(30일 표시 · 90일 잠금)과 IP 차단(최근 로그인 IP 가 차단 목록에 있음)은 날짜 · 접속 IP 가 있어야 해 API 로 만들 수 없다 — 계정만 만든다
const users = [
  { loginId: 'sampleactive1', employeeNo: 'S900001', name: '샘플정상', deptCode: 'D1', role: 'USER', lock: null },
  { loginId: 'sampleinactive1', employeeNo: 'S900002', name: '샘플미사용삼십', deptCode: 'D1', role: 'USER', lock: null },
  { loginId: 'sampledormant1', employeeNo: 'S900003', name: '샘플미사용구십', deptCode: 'D1', role: 'USER', lock: null },
  { loginId: 'samplefailed1', employeeNo: 'S900004', name: '샘플실패', deptCode: 'D1', role: 'USER', lock: 'FAILED' },
  { loginId: 'samplelocked1', employeeNo: 'S900005', name: '샘플관리자잠금', deptCode: 'D1', role: 'USER', lock: 'ADMIN' },
  { loginId: 'sampleipblock1', employeeNo: 'S900006', name: '샘플아이피차단', deptCode: 'D1', role: 'USER', lock: null },
];
/** 계정을 잠그는 실패 횟수 (docs/04. 비밀번호.md §4-1). 같은 IP 10분 10회 실패는 IP 자동 차단이다 (docs/01. 접근 통제.md §2-3-2) */
const FAIL_TIMES = 5;

const PLAN = {
  customer: { label: '고객 관리', path: '/api/customer/create', items: customers },
  board: { label: '게시판', path: '/api/board/create', items: boards },
  'bo-notice': { label: 'BO 공지', path: '/api/bo-notice/save', items: boNotices },
  'service-notice': { label: '서비스 공지', path: '/api/service-notice/save', items: serviceNotices },
  'service-block': { label: '서비스 차단(2099-12-31 예약)', path: '/api/service-block/save', items: serviceBlocks },
  users: { label: '사용자(잠김 상태별)', path: '/api/users/create', items: users },
};

// ---- 실행 ----
if (!process.stdin.isTTY) fail('터미널에서 실행해야 합니다 — 비밀번호를 화면에 보이지 않게 물어야 합니다', 'node scripts/data/seed-sample.mjs 를 터미널에서 직접 실행하세요');
console.log(`[seed] 서버: ${url}`);
console.log('[seed] 같은 ID 로 로그인해 둔 화면은 이 로그인 때문에 로그아웃됩니다 (동시 로그인 차단).');
const loginId = (await ask('ID: ')).trim();
const password = await ask('비밀번호: ', true);
if (!loginId || !password) fail('ID · 비밀번호가 비었습니다', '다시 실행해 입력하세요');

const nonce = await api('/api/auth/nonce');
if (nonce.status !== 200) fail(`1회용 번호를 받지 못했습니다 (HTTP ${nonce.status} ${nonce.json.message ?? ''})`, '접속 IP 가 허용 목록에 있는지, 서버가 떠 있는지 확인하세요');
const sealed = await seal(nonce.json.encapsulationKey, '/api/auth/login', JSON.stringify({ password, nonce: nonce.json.nonce }));
const login = await api('/api/auth/login', { loginId, sealed });
if (login.status !== 200) fail(`로그인하지 못했습니다 — ${login.json.message ?? `HTTP ${login.status}`}`, 'ID · 비밀번호를 확인하세요. 5회 틀리면 계정이 잠깁니다');
if (login.json.mustChangePassword) fail('비밀번호를 바꿔야 하는 계정입니다', '화면에서 로그인해 비밀번호를 바꾼 뒤 다시 실행하세요');
const role = login.json.role;
console.log(`[seed] 로그인: ${loginId} (${role})`);

// 등급이 모자라는 묶음은 건너뛴다 — 공지 · 고객 · 게시판 쓰기는 owner 이상, 서비스 차단은 primary-owner
const allowed = (set) => (set === 'service-block' ? role === 'PRIMARY_OWNER' : role === 'OWNER' || role === 'PRIMARY_OWNER');
const todo = only.filter((s) => allowed(s));
for (const s of only.filter((s) => !allowed(s))) console.log(`[seed] 건너뜀: ${PLAN[s].label} — 이 등급(${role})으로는 넣을 수 없습니다`);
if (todo.length === 0) {
  await api('/api/auth/logout');
  fail('넣을 수 있는 묶음이 없습니다', 'owner 이상(서비스 차단은 primary-owner) 계정으로 실행하세요');
}
console.log('[seed] 넣을 것:');
for (const s of todo) console.log(`  - ${PLAN[s].label} ${PLAN[s].items.length}건`);
if (todo.some((s) => s !== 'users')) console.log('  (같은 스크립트를 다시 돌리면 같은 샘플이 한 번 더 들어갑니다 — 사용자는 이미 있으면 그대로 둡니다)');
const ok = (await ask('넣을까요? [y/N] ')).trim().toLowerCase();
if (ok !== 'y' && ok !== 'yes') {
  await api('/api/auth/logout');
  console.log('[seed] 그만뒀습니다. 아무것도 넣지 않았습니다.');
  process.exit(0);
}

let failed = 0;
for (const s of todo.filter((x) => x !== 'users')) {
  const { label, path, items } = PLAN[s];
  const numbers = [];
  for (const item of items) {
    const r = await api(path, item);
    if (r.status === 200) numbers.push(r.json.number);
    else {
      failed += 1;
      console.error(`[seed] ${label} 실패 — ${r.json.message ?? `HTTP ${r.status}`} (${item.title ?? item.name})`);
    }
  }
  console.log(`[seed] ${label}: ${numbers.length}/${items.length}건 — ${numbers.at(0) ?? '-'} ~ ${numbers.at(-1) ?? '-'}`);
}
// 사용자 — 만들고(이미 있으면 그대로 둔다) 관리자 잠금까지 이 로그인으로 한다. 임시 비밀번호는 쓰지 않으므로 출력하지 않는다
const failTargets = [];
if (todo.includes('users')) {
  let made = 0;
  for (const u of users) {
    const { lock, ...body } = u;
    const r = await api('/api/users/create', body);
    if (r.status === 200) made += 1;
    else if (!String(r.json.message ?? '').includes('이미 있는 ID')) {
      failed += 1;
      console.error(`[seed] 사용자 실패 — ${r.json.message ?? `HTTP ${r.status}`} (${u.loginId})`);
      continue;
    }
    if (lock === 'ADMIN') {
      const l = await api('/api/users/lock', { loginId: u.loginId });
      if (l.status !== 200) {
        failed += 1;
        console.error(`[seed] 관리자 잠금 실패 — ${l.json.message ?? `HTTP ${l.status}`} (${u.loginId})`);
      }
    }
    if (lock === 'FAILED') failTargets.push(u.loginId);
  }
  console.log(`[seed] 사용자: 새로 ${made}개 · 이미 있음 ${users.length - made}개 (${users.map((u) => u.loginId).join(' · ')})`);
}
await api('/api/auth/logout');

// 5회 실패 잠금 — 로그아웃한 뒤 틀린 비밀번호로 로그인한다. 틀린 값은 매번 새로 만든 난수라 누구의 비밀번호도 아니다
for (const id of failTargets) {
  for (let i = 0; i < FAIL_TIMES; i++) {
    const n = await api('/api/auth/nonce');
    if (n.status !== 200) {
      failed += 1;
      console.error(`[seed] 1회용 번호를 받지 못했습니다 (HTTP ${n.status}) — ${id} 실패 잠금을 그만둡니다`);
      break;
    }
    const wrong = `Wrong!${randomBytes(9).toString('base64url')}`;
    const sealedWrong = await seal(n.json.encapsulationKey, '/api/auth/login', JSON.stringify({ password: wrong, nonce: n.json.nonce }));
    await api('/api/auth/login', { loginId: id, sealed: sealedWrong });
  }
  console.log(`[seed] ${id}: 틀린 비밀번호 ${FAIL_TIMES}회 — '잠김 · 5회 실패' 로 보입니다 (이 PC 의 로그인 실패 ${FAIL_TIMES}회가 IP 자동 차단 집계에 더해집니다)`);
}
if (todo.includes('users')) console.log("[seed] sampleinactive1 은 30일, sampledormant1 은 90일 동안 로그인하지 않으면 '장기 미사용 N일' · '잠김 · 장기 미사용' 으로 보입니다. sampleipblock1 은 최근 로그인 IP 가 차단 목록에 있을 때 'IP 차단' 으로 보입니다");
if (failed > 0) fail(`${failed}건을 넣지 못했습니다`, '위 실패 줄의 사유를 확인하고, 필요하면 --only 로 그 묶음만 다시 넣으세요');
console.log('[seed] 끝났습니다. 화면에서 확인하세요. 넣은 기록은 감사 로그에 남았습니다.');
