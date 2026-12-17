// 감사 로그 "설명" 칸의 내용 — 무엇을 칸의 행위 코드 · API 이름이 어떤 작업인지 한글로 (docs/16. 화면.md §1-10).
// 행위 코드의 정의는 docs/09. 감사 로그/02. 레코드.md §2 가 원본이다 — 코드를 더하면 이 파일에도 설명을 더한다.
// 화면에 보이는 문구라 존댓말로 쓴다 (docs/16. 화면.md §5).

export type ActionHelp = { title: string; detail: string };

const H = (title: string, detail: string): ActionHelp => ({ title, detail });

/** 행위 코드 (레코드 §2-1 ~ §2-25) */
const CODES = new Map<string, ActionHelp>([
  [
    'PRIMARY_OWNER_REGISTER',
    H(
      'primary-owner 최초 등록',
      '서비스를 처음 실행했을 때 가장 높은 관리자 계정을 등록한 기록입니다. 누가 칸은 접속 IP 이고, 등록한 ID 는 대상 칸에 나옵니다. 비밀번호는 <비밀번호> 로 가려 남깁니다.',
    ),
  ],
  [
    'PRIMARY_OWNER_RESET',
    H(
      'primary-owner 비밀번호 재설정',
      '서버 관리자가 비상 도구로 재설정을 표시한 뒤, 임시번호와 새 비밀번호로 다시 정한 기록입니다. 누가 칸은 접속 IP 이고, 재설정한 계정은 대상 칸에 나옵니다.',
    ),
  ],
  ['LOGIN', H('로그인', '로그인을 시도한 기록입니다. 성공 · 실패가 결과 칸에 나옵니다. 로그인을 마치기 전이라 누가 칸은 접속 IP 이고, 입력한 ID 는 대상 칸에 나옵니다.')],
  ['PASSWORD_CHANGE', H('비밀번호 변경', '본인이 비밀번호를 바꾼 기록입니다.')],
  ['ACCOUNT_CREATE', H('계정 만들기', '관리자가 계정을 만든 기록입니다. 임시 비밀번호는 기록에 남기지 않습니다.')],
  ['PASSWORD_RESET', H('비밀번호 초기화', '관리자가 다른 사람의 비밀번호를 임시 비밀번호로 초기화한 기록입니다.')],
  ['FILE_UPLOAD', H('파일 올리기', '업무 글에 파일을 올린 기록입니다. 파일 이름은 개인정보가 들어갈 수 있어 남기지 않습니다.')],
  [
    'FILE_DELETE',
    H('첨부 파일 삭제', '업무 글의 첨부 파일을 삭제한 기록입니다. 설정 > 업로드 파일 관리에서 지운 때(API /api/attachments/delete)는 요청 칸에 삭제 사유가 함께 있습니다.'),
  ],
  ['NOTICE_ACK', H('긴급공지 닫기', '로그인 때 뜬 긴급공지를 닫은 기록입니다. 누가 · 언제 · 어떤 공지인지 남습니다.')],
  ['NOTICE_POPUP_CLOSE', H('공지 팝업 닫기', '일반공지 팝업을 닫은 기록입니다. 오늘 하루 보지 않기 선택 여부가 함께 남습니다.')],
  ['NOTICE_POPUP_LIST', H('공지 팝업 조회', '로그인 뒤 보여 줄 공지를 조회한 기록입니다.')],
  ['NOTICE_POPUP_IMAGE', H('공지 이미지 조회', '공지 팝업의 이미지를 불러온 기록입니다.')],
  ['NOTICE_SAVE', H('공지 저장', '공지를 작성 · 수정한 기록입니다. 본문은 기록에 남기지 않습니다.')],
  ['NOTICE_DELETE', H('공지 삭제', '공지와 연결 파일을 삭제한 기록입니다.')],
  ['BLOCK_CHANGE', H('접속 차단 변경', 'BO 또는 서비스 차단을 켜고 끄거나 문구를 바꾼 기록입니다.')],
  ['PII_BREACH_CHANGE', H('개인정보 유출 공지 변경', '유출 공지의 저장 · 게시 · 내림 · 삭제, 대상자 등록 · 삭제, 통지 기록을 남긴 기록입니다. 명단은 건수만 남깁니다.')],
  ['PII_BREACH_LOOKUP', H('유출 본인 조회', '서비스 서버가 이용자의 회원번호로 유출 여부를 조회한 기록입니다. 회원번호는 가려서 남깁니다.')],
  ['RATE_LIMITED', H('요청 횟수 초과', '너무 많은 요청을 보내 막힌 것을 1분 단위로 묶은 기록입니다. 누가 칸은 계정 ID 또는 접속 IP 입니다.')],
  ['IP_DENIED', H('허용되지 않은 IP', '접속이 허용되지 않은 IP 에서 온 요청을 막은 것을 1분 단위로 묶은 기록입니다.')],
  [
    'ACCOUNT_LOCK',
    H(
      '계정 잠금',
      '계정이 잠긴 기록입니다. 요청 칸의 사유가 FAILED 면 비밀번호 5회 실패, DORMANT 면 장기 미사용(자동 작업, 기간은 days), ADMIN 이면 관리자가 잠근 것입니다. 5회 실패는 잠그게 한 요청(trigger)과 같은 시각에 남습니다.',
    ),
  ],
  ['ACCOUNT_UNLOCK', H('계정 잠금 풀기', '관리자가 잠긴 계정을 푼 기록입니다. 요청 칸의 prevReason 이 풀기 전 잠금 사유입니다.')],
  [
    'IP_BLOCK',
    H(
      'IP 차단',
      'IP 를 차단한 기록입니다. 누가 칸이 system:ip-block 이면 서버가 자동으로 막은 것이고, 요청 칸의 reason 이 사유(BURST 연타 · LOGIN_FAILURES 로그인 대입 · ABNORMAL 화면이 만들지 않는 요청 · RATE_LIMITED 요청 횟수 제한 반복), detail 이 근거입니다. 관리자가 막았으면 reason 이 ADMIN 입니다.',
    ),
  ],
  ['IP_BLOCK_REQUEST', H('IP 차단 요청', '사용자가 디바이스 관리에서 자기 로그인 기록의 IP 차단을 요청해 바로 막은 기록입니다. 요청 칸에 IP 와 사유가 있습니다.')],
  ['IP_BLOCK_APPROVE', H('IP 차단 요청 승인', 'owner 이상이 사용자의 IP 차단 요청을 확인해 차단을 그대로 둔 기록입니다.')],
  ['IP_BLOCK_REJECT', H('IP 차단 요청 반려', 'owner 이상이 사용자의 IP 차단 요청을 반려해 차단을 푼 기록입니다.')],
  [
    'SIGNUP_REQUEST',
    H('가입 요청', '로그인 화면에서 가입을 요청한 기록입니다. 누가 칸은 접속 IP 입니다. 이미 있는 ID 나 이미 대기 중인 ID 면 요청이 새로 쌓이지 않아도 같은 기록이 남습니다.'),
  ],
  ['SIGNUP_APPROVE', H('가입 승인', 'primary-owner 가 가입 요청을 승인해 계정을 만든 기록입니다. 요청 칸에 요청 번호 · ID · 준 등급이 있습니다. 임시 비밀번호는 남기지 않습니다.')],
  ['SIGNUP_REJECT', H('가입 반려', 'primary-owner 가 가입 요청을 반려한 기록입니다. 요청 칸에 요청 번호 · ID · 반려 사유가 있습니다.')],
  ['/api/signup/requests', H('가입 요청 조회', '결재 화면에서 가입 요청 목록을 본 기록입니다.')],
  [
    'SYSTEM_SETTING_CHANGE',
    H(
      '시스템 설정 변경',
      'primary-owner 가 설정 > 시스템 설정에서 기능 · 업로드 파일 형식을 켜거나 끈 기록입니다. 요청 칸에 설정 이름(signup · ip-block · foreign-block · account-policy · upload-type:<확장자>) · 바꾼 값 · 바꾸기 전 값이 있습니다.',
    ),
  ],
  ['/api/attachments/list', H('업로드 파일 목록 조회', '설정 > 업로드 파일 관리 화면을 연 기록입니다. 개인정보 보기로 파일 이름 원문을 본 때는 노출 항목별 건수가 함께 남습니다.')],
  ['/api/system-settings', H('시스템 설정 조회', '설정 > 시스템 설정 화면을 연 기록입니다.')],
  ['/api/attachment-types', H('업로드 형식 조회', '첨부를 올리는 화면이 지금 올릴 수 있는 파일 형식을 읽은 기록입니다.')],
  ['/api/system-settings/upload-type', H('업로드 파일 형식 변경', '설정 > 시스템 설정에서 업로드 파일 형식을 켜거나 끈 요청입니다.')],
  [
    'IP_POLICY_ADD',
    H(
      'IP 차단 정책 더하기',
      'primary-owner 가 시스템 설정 > IP 차단에서 차단(IP · 범위 · 나라 · 지역) 또는 허용 IP 를 더한 기록입니다. 요청 칸에 종류(BLOCK · ALLOW) · 대상(IP · GEO) · 값 · 사유가 있습니다.',
    ),
  ],
  ['IP_POLICY_DELETE', H('IP 차단 정책 빼기', 'primary-owner 가 시스템 설정 > IP 차단에서 차단을 풀거나 허용 IP 를 뺀 기록입니다.')],
  ['/api/ip-policy/list', H('IP 차단 정책 조회', '시스템 설정 화면에서 IP 차단 목록을 본 기록입니다.')],
  ['/api/ip-policy/regions', H('IP 차단 지역 목록', 'IP 차단에서 나라를 골라 지역 목록을 받은 기록입니다.')],
  ['/api/me/devices', H('디바이스 관리 조회', '디바이스 관리 화면에서 내가 로그인한 기기 목록을 본 기록입니다.')],
  ['/api/ip-block/requests', H('IP 차단 요청 목록 조회', '결재 화면에서 IP 차단 요청 목록을 본 기록입니다.')],
  ['IP_UNBLOCK', H('IP 차단 풀기', '관리자가 차단된 IP 를 푼 기록입니다. 요청 칸의 prevReason 이 풀기 전 차단 사유입니다.')],
  ['IP_BLOCKED', H('차단된 IP', '차단된 IP 에서 온 요청을 막은 것을 1분 단위로 묶은 기록입니다.')],
  [
    'IP_GEO_LOAD',
    H(
      'IP 위치 DB 넣기',
      'primary-owner 가 설정 > IP 위치 DB 에서 DB-IP CSV 를 올려 넣기 시작한 기록입니다. 요청 칸에 원본 파일 · SHA-384(2026-12-17 전 기록은 SHA-256) · 방식(new 초기화 후 새로 · update)이 있습니다.',
    ),
  ],
  ['/api/ip-geo/load/begin', H('IP 위치 DB 업로드 시작', 'IP 위치 DB 업로드를 연 기록입니다.')],
  ['/api/ip-geo/load/chunk', H('IP 위치 DB 업로드 조각', 'IP 위치 DB 파일 조각 하나를 받은 기록입니다.')],
  ['/api/ip-geo/load/status', H('IP 위치 DB 넣기 상태 조회', '설정 > IP 위치 DB 화면이 넣기 진행 상태를 읽은 기록입니다.')],
  ['/api/ip-geo/info', H('IP 위치 DB 기록 조회', '설정 > IP 위치 DB 화면에서 넣은 기록을 본 기록입니다.')],
  ['/api/ip-geo/options', H('IP 위치 검색 목록 조회', '설정 > IP 위치 DB 화면이 나라 · 지역 고르기 목록을 읽은 기록입니다.')],
  ['/api/ip-geo/ranges', H('IP 위치 구간 목록 조회', '설정 > IP 위치 DB 화면에서 IP · 나라 · 지역 · 도시로 구간을 찾아본 기록입니다.')],
  ['/api/ip-block/list', H('차단 IP 목록 조회', '차단 IP 관리 화면에서 목록을 본 기록입니다.')],
  [
    'ACCOUNT_DORMANT_LOCK',
    H('미접속 계정 잠금 (자동 작업, 이전 기록)', '2026-11-20 전에 서버가 미접속 계정을 자동으로 잠근 기록입니다. 그 뒤로는 계정 잠금(사유 DORMANT)으로 남습니다.'),
  ],
  ['ACCOUNT_HR_DELETE', H('인사 정보 변경으로 계정 삭제 (자동 작업)', '인사 정보(사번 · 부서)가 바뀐 계정을 서버가 자동으로 지운 기록입니다.')],
  ['AD_SESSION_REVOKE', H('AD 계정 로그인 끊기 (자동 작업)', '회사 계정(AD)이 사용 중지되어 서버가 그 로그인을 끊은 기록입니다.')],
  ['LOGIN_NONCE_PURGE', H('1회용 번호 정리 (자동 작업)', '로그인할 때 쓰는 1회용 번호 중 기한이 지난 것을 10분마다 지운 기록입니다. 요청 칸에 지운 건수가 나옵니다.')],
  [
    'SESSION_STATUS',
    H(
      '세션 상태 확인',
      '화면이 열려 있는 동안 1분마다 로그인이 아직 살아 있는지 자동으로 확인합니다. 그 호출을 세션마다 1시간 단위로 묶어 한 줄로 남긴 기록입니다. 사람이 클릭한 것이 아닙니다.',
    ),
  ],
  ['SESSION_TERMINATE', H('이전 로그인 끊기', '같은 계정이 다른 곳에서 새로 로그인해 이전 로그인을 끊은 기록입니다. 새 로그인의 접속 IP 가 함께 남습니다.')],
  ['FILE_DOWNLOAD', H('개인정보 파일 다운로드', '개인정보가 담긴 파일을 내려받은 기록입니다. 사유 · 항목별 건수 · 파일 형식이 함께 남습니다.')],
  ['AUDIT_PURGE', H('감사 로그 정리 (자동 작업)', '보관 기간(5년)이 지난 감사 로그를 지운 기록입니다. 지운 범위와 마지막 줄의 해시가 남아 체인을 이어서 검증할 수 있습니다.')],
  ['PII_ACCESS_REQUEST', H('개인정보 보기 권한 요청', '화면별 개인정보 원문 보기 권한을 결재자에게 요청한 기록입니다.')],
  ['PII_ACCESS_APPROVE', H('개인정보 보기 권한 승인', '결재자가 원문 보기 권한 요청을 승인한 기록입니다.')],
  ['PII_ACCESS_REJECT', H('개인정보 보기 권한 반려', '결재자가 원문 보기 권한 요청을 반려한 기록입니다.')],
  ['PII_VIEW', H('개인정보 원문 보기', '가려진 개인정보의 원문을 본 기록입니다. 어느 화면에서 어떤 항목을 몇 건 봤는지 남습니다.')],
  ['PII_VIEW_AUTH', H('원문 보기 비밀번호 확인', '개인정보 원문을 보기 전에 비밀번호를 다시 확인한 기록입니다. 비밀번호는 <비밀번호> 로 가려 남깁니다.')],
  ['IP_ALLOW_ADD', H('접근 IP 추가', 'primary-owner 가 접근 IP 관리 화면에서 접속을 허용할 IP · 범위를 추가한 기록입니다. 요청 칸에 IP · 범위와 설명이 나옵니다.')],
  ['IP_ALLOW_DELETE', H('접근 IP 삭제', 'primary-owner 가 접근 IP 관리 화면에서 추가 허용 IP 를 삭제한 기록입니다. 요청 칸에 삭제한 IP · 범위가 나옵니다.')],
  ['PII_REENCRYPT', H('개인정보 다시 암호화 (자동 작업)', '암호화 키를 바꾼 뒤 옛 키로 암호화된 값을 새 키로 다시 암호화한 기록입니다.')],
  ['ATTACHMENT_REKEY', H('첨부 파일 키 정리 (자동 작업)', '첨부 파일을 파일마다 다른 키로 바꾸거나, 암호화 키를 바꾼 뒤 파일 키 · 파일 이름을 새 키로 다시 암호화한 기록입니다.')],
]);

/** 공통 라이브러리의 API — 행위 코드가 따로 없으면 API 이름이 그대로 남는다 (레코드 §2-4) */
const APIS = new Map<string, ActionHelp>([
  ['/api/dashboard', H('대시보드 불러오기', '대시보드 · 메뉴 · 내 정보를 불러온 기록입니다. 화면을 열거나 새로 고칠 때마다 남습니다.')],
  ['/api/auth/nonce', H('로그인 준비', '로그인 버튼을 클릭할 때 비밀번호를 암호화해 보낼 1회용 번호를 받은 기록입니다.')],
  ['/api/auth/logout', H('로그아웃', '로그아웃한 기록입니다.')],
  ['/api/health', H('서버 상태 확인', '로그인 화면이 서버와 데이터베이스가 정상인지, 서버를 다시 기동해야 하는지 확인한 기록입니다.')],
  ['/api/auth/registration/status', H('최초 등록 상태 확인', '로그인 화면이 primary-owner 등록 · 재설정 팝업을 띄울지 확인한 기록입니다.')],
  ['/api/session/extend', H('로그인 연장', '곧 로그아웃된다는 안내에서 연장 버튼으로 로그인 시간을 늘린 기록입니다.')],
  ['/api/settings/avatar', H('아바타 바꾸기', '개인정보 창에서 아바타를 바꾼 기록입니다.')],
  ['/api/help/info', H('도움말 보기', '도움말 화면에서 제품 이름 · 버전 · 빌드 시각을 불러온 기록입니다. owner 이상은 구성 버전도 함께 받습니다.')],
  ['/api/boms/sbom', H('SBOM 보기', '도움말 화면에서 소프트웨어 구성 목록(SBOM)을 불러온 기록입니다.')],
  ['/api/boms/cbom', H('CBOM 보기', '도움말 화면에서 암호 구성 목록(CBOM)을 불러온 기록입니다.')],
  ['/api/audit/list', H('감사 로그 조회', '감사 로그 화면에서 기록을 찾아본 기록입니다.')],
  ['/api/audit/verify', H('감사 로그 체인 검증', '감사 로그 화면에서 지금 검증 버튼으로 기록의 변조 여부를 확인한 기록입니다.')],
  ['/api/users/list', H('계정 목록 조회', '사용자관리 화면에서 계정 목록을 본 기록입니다.')],
  ['/api/users/role', H('등급 바꾸기', '관리자가 계정의 등급을 바꾼 기록입니다.')],
  ['/api/users/lock', H('계정 잠그기 (이전 기록)', '2026-11-20 전에 관리자가 계정을 잠근 기록입니다. 그 뒤로는 계정 잠금(사유 ADMIN)으로 남습니다.')],
  ['/api/users/unlock', H('계정 잠금 풀기 (이전 기록)', '2026-11-20 전에 관리자가 잠긴 계정을 푼 기록입니다. 그 뒤로는 계정 잠금 풀기로 남습니다.')],
  ['/api/users/delete', H('계정 삭제', '관리자가 계정을 지운 기록입니다.')],
  ['/api/users/terminate', H('강제 로그아웃', '관리자가 접속 중인 사용자를 강제로 로그아웃시킨 기록입니다.')],
  ['/api/users/blocked/list', H('로그인 막힌 ID 조회', '없는 ID 로 여러 번 실패해 막힌 ID 목록을 본 기록입니다.')],
  ['/api/users/blocked/unblock', H('막힌 ID 풀기', '관리자가 로그인이 막힌 ID 를 푼 기록입니다.')],
  ['/api/pii-access/approvers', H('결재자 목록 조회', '권한을 요청할 결재자 목록을 불러온 기록입니다.')],
  ['/api/pii-access/targets', H('요청할 화면 목록 조회', '원문 보기 권한을 요청할 수 있는 화면 목록을 불러온 기록입니다.')],
  ['/api/pii-access/list', H('권한 요청 목록 조회', '개인정보 권한 관리 화면에서 요청 목록을 본 기록입니다.')],
  ['/api/ip-allow/list', H('접근 IP 목록 조회', '접근 IP 관리 화면에서 허용 IP 목록을 본 기록입니다.')],
  ['/api/pii-access/history', H('권한 이력 조회', '개인정보 보기 권한의 이력을 본 기록입니다.')],
]);

/** 업무 화면 API — `/api/<메뉴 id>/<기능>` (docs/14. 빌더 구조.md §6) */
const FEATURES = new Map<string, string>([
  ['list', '목록 조회'],
  ['detail', '상세 보기'],
  ['create', '등록'],
  ['update', '수정'],
  ['delete', '삭제'],
  ['download', '다운로드'],
]);

/** 행위 코드 · API 이름의 설명. 모르면 undefined */
export function actionHelp(action: string, menus: { id: string; name: string }[]): ActionHelp | undefined {
  const known = CODES.get(action) ?? APIS.get(action);
  if (known) return known;
  const m = /^\/api\/([^/]+)\/([^/]+)$/.exec(action);
  if (!m) return undefined;
  const menu = menus.find((x) => x.id === m[1]);
  const feature = FEATURES.get(m[2]);
  if (!menu || !feature) return undefined;
  return H(`${menu.name} — ${feature}`, `업무 화면 "${menu.name}" 에서 ${feature}을(를) 한 기록입니다.`);
}
