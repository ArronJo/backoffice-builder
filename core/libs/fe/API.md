# @backoffice/fe ↔ 서버 API 약속

서버 구현: `core/libs/be/starter/src/main/kotlin/backoffice/server/` — 이 표와 다르면 서버 코드가 맞다.

## 1. 공통

| 번호 | 내용 |
|---|---|
| 1-1 | 모든 API 는 `POST /api/...`, 본문 JSON. **숫자는 문자열로** 보낸다 (`"page": "1"`) — 따옴표 없는 숫자는 400 `NUMBER_NOT_STRING` (docs/02 §1-2) |
| 1-2 | 오류 응답 `{code, message, ...}` — 화면은 `message` 를 그대로 보여 준다 |
| 1-3 | 모든 응답 헤더 `Session-Expires-In` = 세션이 끊기기까지 남은 초 (docs/03 §6-7) |
| 1-4 | 401 `SESSION_ENDED` `{reason, message, at, ip}` · 401 `LOGIN_REQUIRED` → 로그인 화면으로. 사유 · 시각 · IP 는 주소가 아니라 그 탭의 `sessionStorage` (`backoffice.ended`) 로 넘기고 로그인 화면이 한 번 읽고 지운다 (docs/03 §6-20 · §6-29 · §7) |
| 1-5 | 403 `PASSWORD_CHANGE_REQUIRED` → `/password` 로 (docs/16 §1-4) |
| 1-6 | 세션은 쿠키 `__Host-sid` (HttpOnly) — 화면은 만지지 않는다. `fetch(..., {credentials: 'same-origin'})` |
| 1-7 | 한 페이지 건수 `10 · 25 · 50`, 기본 10 (docs/16 §3-1). 목록 응답 `{items, page, size, total}` |
| 1-8 | 409 `DUPLICATE_REQUEST` — 같은 요청이 100ms 안에 다시 와 거절됨. 화면은 `post` · `postFile` 이 같은 요청을 먼저 합치므로 보통 보지 않는다 (docs/02 §4-4) |
| 1-9 | 처리기에 닿기 전 거절 — 403 `IP_DENIED`(허용 목록 밖, docs/01 §1) · 403 `IP_BLOCKED`(차단 IP — `api.ts` 가 `/blocked` 로 간다, docs/01 §2-5) · 429 `RATE_LIMITED`(docs/02 §4). 순서는 docs/11 §2-1-1 |

## 2. 비밀번호 봉투 (docs/03 §5)

| 번호 | 내용 |
|---|---|
| 2-1 | `POST /api/auth/nonce` → `{nonce, encapsulationKey, expiresIn}` — `encapsulationKey` 는 ML-KEM-1024 캡슐화 키 1568바이트의 base64url(패딩 없음) |
| 2-2 | 봉투 `sealed = {kem, iv, data}` (모두 base64url 패딩 없음) — `@noble/post-quantum` 의 `ml_kem1024.encapsulate(ek)` → `{cipherText(kem 1568B), sharedSecret(32B)}`. sharedSecret 을 AES-256-GCM 키로 Web Crypto 에 넣고 iv 12바이트 난수, 태그 128비트, **AAD = 부르는 API 경로의 UTF-8** (예: `/api/auth/login`) |
| 2-3 | 봉투 안 평문 = JSON `{...값들, "nonce": "<2-1 의 nonce>"}`. 봉투마다 번호를 새로 받는다 (1분, 1회) |
| 2-4 | 암호화 코드는 한 파일에 모은다 (docs/03 §5-10). Web Crypto 의 ML-KEM 은 쓰지 않는다 (§5-9) |

| API | 봉투 안 값 | AAD |
|---|---|---|
| `/api/auth/login` `{loginId, sealed}` | `password` | `/api/auth/login` |
| `/api/auth/registration` `{loginId, employeeNo, name, sealed}` | `code, password, confirm` | `/api/auth/registration` |
| `/api/auth/registration/reset` `{sealed}` | `code, password, confirm` | `/api/auth/registration/reset` |
| `/api/password/change` `{sealed}` | `current, next, confirm` | `/api/password/change` |
| `/api/pii/auth` `{api, query, sealed}` | `password` | `/api/pii/auth` |

## 3. 로그인 · 세션 · 최초 등록

| API | 응답 · 오류 |
|---|---|
| `/api/health` | `{status: "UP" \| "DB_DOWN" \| "RESTART_NEEDED"}` — 로그인하지 않아도 된다. `RESTART_NEEDED` 는 서버가 읽는 jar · 클래스 파일이 기동 뒤 바뀐 것 (docs/16 §1-12). 시스템명 · 로고 · 파비콘을 설정했으면 `brand: {name, logo, favicon, nameFont, nameFontText}` (그림은 data URI, 글꼴은 화면 서버 주소, 없는 칸 null — docs/16 §1-37) |
| `/api/auth/registration/status` | `{mode: "REGISTER" \| "RESET" \| null}` — null 이 아니면 등록(재설정) 팝업 (docs/05 §2 · §3-2-1, 문구 §2-10 ~ §2-13) |
| `/api/auth/login` | `{loginId, role, mustChangePassword}` · 401 `LOGIN_FAILED` / `ACCOUNT_LOCKED` · 400 `NONCE` |
| `/api/session/status` | `{active, remaining, absoluteRemaining, ended: {reason, message, at, ip} \| null}` — 마지막 사용 시각을 바꾸지 않는다 |
| `/api/session/extend` | 같은 모양 |
| `/api/auth/signup` `{loginId, sealed}` — 봉투 안 `{employeeNo, name, deptCode, reason, nonce}` | `{message}` — 로그인하지 않아도 된다. 문구는 언제나 같다(ID 가 있는지 알 수 없다). 400 형식 오류 · 대기 100건 초과 (docs/06 §5) |
| `/api/auth/unlock-request` `{loginId, sealed}` — 봉투 안 `{password, nonce}` | `{message}` — 로그인하지 않아도 된다. 언제나 200 · 같은 문구(비밀번호가 맞는지 · 잠겼는지 알 수 없다). 봉투 · 1회용 번호 오류만 400 (docs/03 §2-8-1) |
| `/api/signup/requests` | primary-owner — 가입 요청 대기 · 최근 30일 처리 `[{id, loginId, name(가림), employeeNo, deptCode, reason, requestedIp, requestedAt, status, role, reviewer, reviewedAt, rejectReason, taken}]` |
| `/api/signup/requests/approve` `{id, role, sealed}` | 봉투 `password`(본인). `{message, loginId, tempPassword}` — 임시 비밀번호는 이 응답에만 · 400 `PASSWORD_MISMATCH` |
| `/api/signup/requests/reject` `{id, reason, sealed}` | 봉투 `password`(본인). `{message}` |
| `/api/unlock/requests` | owner 이상 — 잠금 해제 요청 대기 · 최근 30일 처리 `[{id, loginId, requestedIp, requestedAt, status, reviewer, reviewedAt, rejectReason, lockedReason, approvable}]` |
| `/api/unlock/requests/approve` `{id}` | `{message}` — 잠금 해제. 자기보다 낮은 등급만(403) · 대기가 아니면 404 |
| `/api/unlock/requests/reject` `{id, reason}` | `{message}` — 사유 1 ~ 200자(400). 승인과 같은 등급 규칙 |
| `/api/auth/logout` | `{ok}` |

화면 규칙 (docs/03 §6-5 ~ §6-9 · §6-18 · §6-31 · §8): 1분마다 상태 확인 · 끊기 10분 전 연장 팝업 · 최대 6시간 10분 전 안내 팝업(연장 없음) · 띄우기 직전 · 로그아웃 직전에 상태 확인을 한 번 더.

## 4. 대시보드 — `/api/dashboard`

`{me: {loginId, role, kind, mustChangePassword, passwordDaysLeft, passwordExpiring, avatar}, menus: [{id, name, order, features: [...], approval: [...]}], common: {loginAt, previousLoginAt, secondPreviousLoginAt, failuresBeforeLogin, sessionRemaining, absoluteRemaining}, alerts: [{code, message, raisedAt}], counts: {locked, blocked, online}, pendingApprovals: [Approval], recentDecisions: [Approval], myRequests: [Approval], avatars: [string], loginStats: [{period, users, logins}], loginWeek: [LoginPoint], loginYear: [LoginPoint]}`, `LoginPoint = {key, users, logins, totalUsers, totalLogins}`. 셋 다 owner 이상만(아니면 `[]`). `period` 는 `month · quarter · year`. `loginWeek` 는 이번 주 월요일부터 오늘까지 하루씩(key `YYYY-MM-DD`), `loginYear` 는 1월부터 이번 달까지(key `YYYY-MM`), `total*` 은 첫 칸부터 누적 (docs/16 §2-11)

`Approval = {id, kind, target, requester, requesterEmployeeNo, status, requestedAt, decidedAt, expiresAt, longWaiting}`. `role` 은 `PRIMARY_OWNER · OWNER · APPROVER · USER · AUDITOR` 또는 null(권한 풀림). 화면 구성은 docs/16 §2.

`avatar` 는 고른 아바타(없으면 null), `avatars` 는 이 사람이 고를 수 있는 값 — 색 이름(화면의 `avatars.tsx` 가 색으로 바꾼다), `animal-cat` 처럼 `animal-` 로 시작하는 동물 그림, `object-` 로 시작하는 사물 그림, 또는 `po-1` 처럼 `po-` 로 시작하는 primary-owner 전용 그림. 바꾸기는 `/api/settings/avatar` `{avatar}` → `{avatar}` (고를 수 없는 값 400, 남의 전용 그림 403). 규칙: docs/16 §1-6.

## 5. 사용자관리 (owner 이상) — docs/06

| API | 본문 | 응답 |
|---|---|---|
| `/api/users/list` | `{q, deptCode, role, state(LOCKED·ISSUED·ONLINE·EXPIRING), overseas, page, size}` | 목록. 칸 `loginId, name(마스킹), employeeNo, deptCode, role, roleValid, status(ISSUED·CHANGED), lockedReason(FAILED·DORMANT·ADMIN), online, passwordChangedAt, passwordExpiring, createdAt, createdBy, login, login2` (`login = {at, ip, browser, os, country}`) |
| `/api/users/create` | `{loginId, employeeNo, name, deptCode, role}` | `{account, tempPassword}` — 임시 비밀번호는 이때 한 번만 보여 준다 |
| `/api/users/role` | `{loginId, role}` | 칸 |
| `/api/users/unlock` · `/lock` · `/delete` · `/terminate` | `{loginId}` | `unlock` · `lock` 은 칸. 감사 행위 코드는 `ACCOUNT_UNLOCK` · `ACCOUNT_LOCK`(사유 `ADMIN`) (docs/09 레코드 §2-26 · §2-27) |
| `/api/users/reset-password` | `{loginId}` | `{account, tempPassword}` |
| `/api/users/blocked/list` · `/blocked/unblock` | `{}` · `{loginId}` | `[{loginId, failedCount, blockedAt}]` |

나라를 보여 주는 화면에 DB-IP.com 링크를 넣는다 (docs/06 §4-7).

## 5-9. 디바이스 관리 · IP 차단 요청 — docs/01 §2-9

| API | 본문 | 응답 |
|---|---|---|
| `/api/me/devices` (모든 등급) | `{}` | `{days, myIp, devices: [{ip, device, browser, os, country, region, city, lastAt, logins, current, block}]}` — `block` 은 null · `BLOCKED` · `PENDING` · `APPROVED` |
| `/api/me/devices/block` (모든 등급) | `{ip, reason}` | `{message}` |
| `/api/ip-block/requests` (owner 이상) | `{}` | `[{id, ip, requester, reason, requestedAt, status, reviewer, reviewedAt, country, region, city, stillBlocked}]` |
| `/api/ip-block/requests/approve` · `/reject` (owner 이상, 자기 요청 제외) | `{id}` | `{message}` |

## 5-10. IP 위치 DB (owner 이상) — docs/16 §1-30

| API | 본문 | 응답 |
|---|---|---|
| `/api/ip-geo/info` | `{}` | `{path, exists, bytes, meta: {source, sha384, mode, rows_in_file, imported_at, imported_by?} \| null, canLoad, chunkBytes, maxBytes}` — `meta.sha384` 는 원본 파일의 SHA-384. 2026-12-17 전에 넣은 기록은 `sha384` 대신 `sha256` |
| `/api/ip-geo/load/begin` (primary-owner) | `{name, size}` | `{id}` — 이미 진행 중이면 409 `GEO_BUSY` |
| `/api/ip-geo/load/chunk` (primary-owner, multipart) | `id` · `index`(0부터 순서대로) · `file`(25MB 아래) | `{message}` |
| `/api/ip-geo/load/finish` (primary-owner) | `{id, mode}` — mode `new`(초기화 후 새로) · `update` | `{message}` — 넣기는 뒤에서 돈다 |
| `/api/ip-geo/load/status` | `{}` | `{state, source, mode, by, received, total, rows, message, startedAt, finishedAt}` — state `IDLE · UPLOADING · LOADING · DONE · FAILED` |
| `/api/ip-geo/ranges` | `{from, country, region, city, size}` — from 은 IP(그 IP 가 든 구간부터, 끝의 점 · 공백은 뗀다), 비우면 처음부터. 지역 · 도시는 나라와 함께. size 10 · 25 · 50 | `{rows: [{start, end, country, region, city}], next, hit}` — next 는 다음 쪽 시작 IP(끝이면 null), hit 는 from 이 든 구간의 시작 IP |
| `/api/ip-geo/options` | `{country}` — 비우면 나라 코드 목록, 주면 그 나라의 지역 목록 | `[string]` |

## 6. 감사 로그 (감사인 · owner 이상) — `/api/audit/list`

`{from: "YYYY-MM-DD", to, actor, action, result, page, size}` → `{page: {items: [{seq, occurredAt, actor, action, result, record}], ...}, lastVerify: {verifiedAt, ok, firstBad} | null}`. 기간 필수, 기본 오늘 (docs/09/01 §5-8).

`/api/audit/verify` — `{}` → `{verifiedAt, ok, firstBad}`. 이미 도는 중이면 409 `VERIFY_RUNNING` (docs/09/01 §5-9).

목록의 각 줄에는 `ip` · `browser` · `os` 가 함께 온다 — 레코드의 `client` (docs/09 레코드 §1-13). 없으면 null. `target` 은 대상 — `account.loginId`, 없으면 `request.loginId`, 둘 다 없으면 null (docs/16 §1-17).

## 7. 개인정보 보기 권한 · 원문 보기 — docs/07 §4 · §6

| API | 본문 | 응답 |
|---|---|---|
| `/api/pii-access/approvers` | | `[{loginId, name, role, deptCode}]` |
| `/api/pii-access/targets` | | `[{kind(PII_VIEW·FEATURE), target, name}]` |
| `/api/pii-access/request` | `{kind, target, approver, sealed}` — sealed 는 본인 비밀번호 봉투(AAD 이 경로) | `{message, id?}` — 문구는 서버가 준다. 비밀번호가 틀리면 400 `PASSWORD_MISMATCH` |
| `/api/pii-access/approve` · `/reject` | `{id, sealed}` — 결재자 비밀번호 봉투(AAD 각 경로) | `{message}` · 400 `PASSWORD_MISMATCH` |
| `/api/pii-access/list` | `{status(PENDING·APPROVED·REJECTED·EXPIRED), page, size}` | 목록 |
| `/api/pii-access/history` | `{page, size}` | 목록 `{id, requestId, event, actor, target, detail, at}` |
| `/api/pii/auth` | `{api, query, sealed}` | `{token}` · 403 `PII_ACCESS_REQUIRED` / `PII_ACCESS_EXPIRED` (`target`) · 400 `PASSWORD_MISMATCH` |

원문 보기: `query` 는 원문으로 받을 요청 본문 **문자열 그대로**다. 토큰을 받으면 같은 API 를 헤더 `Pii-Reveal: <token>`, 본문 `query` 바이트 그대로 부른다 — 1분 · 1회. 실패 403 `PII_REVEAL_EXPIRED`. 원문은 그 화면 상태에만 두고 저장소에 두지 않는다 (§4-6). 결재자 · 감사인에게는 "개인정보 보기" 버튼을 보이지 않는다.

## 8. 업무 화면 (생성 코드) — `/api/<메뉴 id>/...`

| 기능 | 본문 | 응답 |
|---|---|---|
| list | `{<search 칸>, page, size}` | 목록 `{number, <list 칸>}` |
| detail | `{number}` | 모든 칸 + `createdAt, createdBy, updatedAt, updatedBy` |
| create | 칸들 | detail |
| update | `{number, 바꿀 칸}` | detail |
| delete | `{number}` | `{deleted}` |
| download | `{reason, <search 칸>}` | CSV 파일 (`text/csv`). 사유 없으면 400 "다운로드 사유를 입력하세요." |

`approval` 기능은 사용자에게 403 `APPROVAL_REQUIRED` (`target = "<메뉴 id>.<기능>"`) — 결재 요청(kind `FEATURE`)으로 이어 준다. 쓸 수 없는 기능의 버튼은 숨긴다 (docs/14 §6-9). 칸 타입: string · date(YYYY-MM-DD) · boolean · decimal · integer (숫자도 문자열).

## 8-1. SBOM · CBOM — `/api/boms/sbom` · `/api/boms/cbom` (owner 이상)

`/api/boms/sbom` → `{be: Sbom, fe: Sbom}`, `Sbom = {available, spec, generatedAt, tool, components: [{group, name, version, license, purl}]}`. `/api/boms/cbom` → `{available, spec, algorithms: [{name, primitive, parameterSet, mode, functions: [...], purpose}]}`. 파일이 없으면 `available: false`. 규칙: docs/16 §1-8.

## 8-2. 도움말 — `/api/help/info` (로그인한 누구나)

본문 없음 → `{product, version, builtAt, components}`. `product` · `version` · `builtAt`(ISO 시각)은 빌드가 쓴 `META-INF/build-info.properties` 에서 읽고, 없으면 null(화면은 "확인 불가"). `components` 는 **owner 이상만** `[{label, value}]`, 그 밖의 등급은 null — 서버가 뺀다. 값을 읽지 못한 칸은 `확인 불가`. 규칙: docs/16 §1-24.

## 8-3. 올릴 수 있는 첨부 형식 — `/api/attachment-types` (로그인한 USER 이상)

본문 없음 → `{accept, exts}` — 지금 켠 형식만. `accept` 는 파일 고르기 칸 값(`.jpg,.jpeg,.png,…`), `exts` 는 확장자 목록(점 없음). 켠 형식이 없으면 `exts: []`. 화면의 목록은 안내용이고 판정은 업로드 때 서버가 다시 한다. 규칙: docs/21 §4-8.

## 9. 오픈소스 고지 — `/oss.json` (public)

`[{group, name, version, license, texts: [원문...]}]` — `cli oss` 가 만든다. `group` 은 `BE` · `FE` 구분이다. 로그인하지 않아도 본다 (docs/15 §4-5).

## 10. 접근 IP 관리 (owner 이상 보기 · primary-owner 만 바꾸기) — docs/01 §1-5

| API | 등급 | 본문 | 응답 |
|---|---|---|---|
| `/api/ip-allow/list` | owner 이상 | | `{base: [{entry, range}], added: [{entry, range, memo, createdBy, createdAt}], myIp, myIpAllowedBy, canEdit}` — `range` 는 허용 범위 글자(`10.1.0.0 ~ 10.1.255.255 (65,536개)`, IPv6 범위의 개수는 `2^n`, IP 하나면 그 주소), `myIpAllowedBy` 는 내 접속 IP 를 허용한 항목(없으면 null), `canEdit` 은 primary-owner 인가 |
| `/api/ip-allow/add` | primary-owner | `{entry, memo}` | `{message}` · 400 (형식 · 넓이 · 중복 · 설명 · 개수) |
| `/api/ip-allow/delete` | primary-owner | `{entry}` | `{message}` · 404 없는 항목 · 400 지우면 내 접속 IP 가 막힐 때 |

`base` 는 설정 파일 목록이라 화면에서 바꾸지 않는다. `entry` 형식 · 넓이 · 개수 규칙은 docs/01 §1-3 · §1-5.

## 10-1. 차단 IP 관리 (owner 이상 보기 · primary-owner 만 바꾸기) — docs/01 §2

| API | 등급 | 본문 | 응답 |
|---|---|---|---|
| `/api/ip-block/list` | owner 이상 | | `{rows: [{entry, range, reason, detail, createdBy, createdAt}], myIp, canEdit}` — `reason` 은 `BURST` · `LOGIN_FAILURES` · `ABNORMAL` · `RATE_LIMITED` · `ADMIN`, 자동 차단의 `createdBy` 는 `system:ip-block` |
| `/api/ip-block/add` | primary-owner | `{entry, memo}` | `{message}` · 400 (형식 · 넓이 · 중복 · 사유 · 내 접속 IP 포함) |
| `/api/ip-block/delete` | primary-owner | `{entry}` | `{message}` · 404 없는 항목 |

막힌 IP 의 모든 API 는 `403 IP_BLOCKED` — `api.ts` 가 받으면 `/blocked` 로 간다.

## 10-2. 시스템 설정 — 업로드 파일 형식 (primary-owner 만) — docs/21 §4-8

| API | 본문 | 응답 |
|---|---|---|
| `/api/system-settings` | | 시스템 설정 전체. 그 안의 `uploadTypes: [{key, exts, group, label, check, checkLabel, enabled, defaultEnabled, updatedBy, updatedAt}]` — `check` 는 `CONTENT` · `PICTURE` · `TEXT` · `LIST` · `TYPE`, `updatedAt` 이 빈 글자면 처음 값 |
| `/api/system-settings/upload-type` | `{name, enabled}` — `name` 은 `key`(첫 확장자) | `/api/system-settings` 와 같다 · 400 "없는 형식입니다." (목록 밖). 감사 `SYSTEM_SETTING_CHANGE`(docs/09. 감사 로그/02. 레코드.md §2-44) |

## 11. 화면 IP 확인 — `GET /ip-check` (API 아님)

화면 서버의 proxy(`@backoffice/fe/ip-gate`)가 화면 · public 파일을 내주기 전에 부른다. 본문 없음. 허용 204 · 거절 403(응답 본문 없음) · 차단 IP 403(본문 `{"code":"BLOCKED","ip","blockedAt"}`, docs/01 §2-5) — 3초 안에 답이 없으면 화면 서버가 503 으로 막는다. 받은 `X-Forwarded-For` 를 그대로 넘긴다. 규칙: docs/01 §1-8.
