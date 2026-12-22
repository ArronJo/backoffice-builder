# 변경 기록

고친 것을 날짜순(최근이 위)으로 적는다. 판 번호는 SemVer(`x.y.z`)를 따르고 사람이 정한다 — 지금 판은 `core/gradle.properties` 의 `version`.

| 분류 | 뜻 |
|---|---|
| 추가 | 새 기능 · 새 파일 |
| 변경 | 동작이 바뀐 것 |
| 수정 | 결함을 고친 것 |
| 보안 | 보안 관련 조치 |
| 문서 | 문서만 바뀐 것 |

## [미출시] — 0.1.0

### 2026-12-22

- 보안: 올리는 파일 · 압축 안 항목 · 메일 첨부의 이름에 Windows 가 받지 않는 글자(`\ / : * ? " < > |`) · 제어 · 서식 글자가 있으면 거절한다. 전에는 `\` 를 폴더 구분으로 바꿔 읽어 `run.e\xe` 처럼 검사기와 메일 프로그램이 다르게 읽는 이름이 통과했다 (`docs/21. 파일 저장.md` §4-10).

### 2026-12-21

claude-security 점검(`CLAUDE-SECURITY-20261217-094650`)에서 검증을 통과한 패치 8건을 반영했다.

- 보안: 감사 기록 한 줄을 16KB 아래로 묶는다(`RecordLimit`). 로그인한 요청 · 다운로드 사유도 포함한다. 넘는 값은 앞뒤 일부 · 길이 · SHA-384 만 남긴다 (`docs/09. 감사 로그/01. 요구사항.md` §2-8-4).
- 보안: docx 첨부의 필드 코드 검사(`AttachmentInspector.rejectFields`)가 DOCTYPE 이 있는 부품을 거절한다. 전에는 안쪽 엔티티를 겹쳐 펼쳐 작은 문서 하나로 서버 CPU 를 오래 쓸 수 있었다 (`docs/21. 파일 저장.md` §4-6-4).
- 보안: 사용자 차단 요청(`/api/me/devices/block`)이 화면 서버 · 신뢰 프록시 주소, 기본 허용 목록의 단일 주소, 최근 90일 다른 계정도 로그인한 주소를 거절한다 (`docs/01. 접근 통제.md` §2-9).
- 보안: multipart 본문을 처리기가 요청할 때만 읽는다(`spring.servlet.multipart.resolve-lazily=true`). 전에는 `/api` 밖 경로로 보낸 업로드도 검사 없이 메모리에 올렸다.
- 보안: 원문 보기 권한 요청의 `query` 를 감사 로그에 `<개인정보>` 로 남긴다(`RevealAuth.query` 에 `@Pii`).
- 보안: PDF 구조 검사가 `/EF` 열쇠가 있는 사전을 거절한다. FileAttachment 주석 등 이름 트리 밖에 단 내장 파일도 막는다 (`docs/21. 파일 저장.md` §4-2-2).
- 보안: 디바이스 관리의 로그인 기록이 인사 동기화 삭제(`ACCOUNT_HR_DELETE`)와 대기 표의 삭제 기록도 기준으로 삼는다. 같은 ID 로 들어온 다른 사람에게 지운 계정의 접속 IP 가 보이지 않는다.
- 보안: 화면 서버 IP 검사 제외 목록에서 쓰이지 않던 `_next/webpack-hmr` 를 뺐다. `/_next/webpack-hmr…` 주소도 IP 검사를 거친다.
- 보안: 첨부 내용 검사 · 악성코드 검사를 DB 트랜잭션 밖에서 한다(`Attachments.prepare`). 전에는 PDF · 문서 · 그림을 해석하는 동안 DB 쓰기 잠금을 쥐어 다른 사람의 쓰기(로그인 포함)가 5초 뒤 실패했다. 같은 종류의 검사가 돌고 있으면 최대 30초 기다린다 (`docs/21. 파일 저장.md` §5-13).
- 보안: 가입 요청의 출처당 대기 상한(5건)을 IPv6 는 /64 대역째 센다. 전에는 대역 안에서 주소만 바꿔 전체 대기 100건을 혼자 채울 수 있었다 (`docs/06. 사용자 관리.md` §5-3).
- 변경: 백엔드는 기본으로 `127.0.0.1` 에서만 받고(`server.address`), 연결 한 번의 기다림을 20초로 명시한다. 운영은 앞단 프록시(본문 버퍼링 · 연결 제한)를 필수로 둔다 — 느린 본문 공격 대비 (`docs/25. 배포.md` §6).
- 추가: **잠긴 계정의 잠금 해제 요청** — 로그인이 `계정이 잠겼습니다.` 로 끝나면 로그인 화면에서 비밀번호를 넣어 요청하고, owner 이상이 결재 메뉴에서 승인 · 반려한다(자기보다 낮은 등급만). 응답은 비밀번호가 맞든 틀리든 언제나 같고, 맞는 비밀번호 · 잠긴 계정일 때만 요청이 쌓인다. 인증 예외 API 가 9개가 됐다(`/api/auth/unlock-request`), 표 `bo_unlock_request`(마이그레이션 V31, 더하기만), 감사 `UNLOCK_REQUEST` · `UNLOCK_REJECT`, 승인은 `ACCOUNT_UNLOCK` (`docs/03. 로그인.md` §2-8-1 — 보안 점검 F6).
- 보안: **rar 첨부를 받지 않는다** — 안을 볼 수 없어 매크로 문서 · 실행 파일이 그대로 들어왔다. 형식 목록에서 뺐고, DB 에 남은 설정 줄 `upload-type:rar` 은 무시한다. 이미 올린 rar 는 남는다 (`docs/21. 파일 저장.md` §4-9-5 — 보안 점검 F16 · F21).
- 보안: **eml 첨부의 안을 검사한다** (전: 형식만 확인) — 메일 구조를 머리글만 따라가며(전달 메일 안 포함) 첨부 이름에 압축과 같은 이름 규칙(실행 파일 · 매크로 문서 · 압축 · 폴더 밖 이름)을 건다. 암호 · 서명 봉투 · winmail.dat 조각, 조각 100개 초과 · 겹침 10단 초과 · 전달 메일 3겹 초과는 거절한다. 검사 수준이 `안의 목록 검사` 로 바뀌었다 (`docs/21. 파일 저장.md` §4-9-4 — 보안 점검 F16 · F21).
- 보안: **감사 로그 키 교체 시점을 설정에 고정한다** (보안 점검 F18) — 전에는 물러난 kid 키를 가진 사람이 DB 를 고쳐 교체 뒤 끝쪽을 모두 그 kid 로 다시 쓰면 kid 가 줄지 않아 검증을 통과했고, 대기 표는 설정의 어느 kid 로 만든 줄이든 받아 지금 키로 이어 주었다. 이제 `backoffice.keys.hmac-kid-from=<kid>:<첫 줄 번호>` 부터는 더 작은 kid 의 줄을 어긋남으로 보고(서버 검증 · `scripts/check/verify-audit-chain.py --kid-from`), 대기 표는 지금 kid 의 줄만 받는다(아니면 `[AUDIT_CHAIN_STOPPED]`). 서버는 끌 때 대기 표를 비운다. 설정이 틀리면 기동을 막고, 키를 바꿨는데 값이 없으면 경고한다. 이 서버는 `hmac-kid-from=2:4715` (`docs/10. 암호화/03. 해시.md` §3-10 ~ §3-12 · §3-5-1).
- 추가: 새 라이브러리 Apache James Mime4j 0.8.16(`apache-mime4j-core`, Apache-2.0) — eml 구조 읽기. 의존성 확인 목록에 jar · pom 의 sha256 을 넣었고 Maven Central 원본과 같다 (`docs/13. 기술 스택.md` §1-26).
- 보안: docx 필드 검사가 호환 표기(`mc:Ignorable` · `mc:ProcessContent` · `mc:AlternateContent` 갈래 · 접두어 다시 묶기)로 건너뛰던 내용도 한 번에 다 읽는다. Word 가 버리거나 넣을 수 있는 구역에서 바깥 필드를 넘기거나 닫는 것 · 바깥 필드 코드에 글자를 잇는 것을 거절하고, 구역 안에서 끝나는 필드(글상자 속 PAGE 등)는 받는다. 코드 자리의 `w:t` · `fldSimple` 결과도 코드로 보고, 65,536자를 넘는 코드도 첫 낱말을 본다. 루트 접두어가 비ASCII 인 부품도 검사한다 (보안 점검 F8, `docs/21. 파일 저장.md` §4-6-4).
- 보안: 압축 첨부 안의 매크로를 담을 수 있는 옛 오피스 · Visio · OneNote · Access · OpenDocument · 웹 쿼리 · Outlook 형식(`doc` · `xls` · `ppt` · `rtf` · `msg` 등)과 이름이 없는 항목을 거절한다. OOXML · `xml` · `pub` 은 그대로 받는다. 메일 첨부도 같은 목록이다 (`docs/21. 파일 저장.md` §4-9-1-1 — 보안 점검 F16).
- 보안: 압축 첨부 안의 링크 — zip · 7z 는 심볼릭 링크 · 재분석 지점을 거절하고, tar 는 따라가서 폴더 밖으로 나가는 링크 · 링크 아래 항목을 거절한다. 전역 PAX · xstar 머리글이 있는 tar 도 거절한다 (`docs/21. 파일 저장.md` §4-9-6 — 보안 점검 F21).
- 보안: 7z 첨부의 머리글을 먼저 검사한다(`SevenZHeader`) — 눌린 머리글은 LZMA · LZMA2 단계 하나 · 사전 64MiB · 풀린 크기 16MiB 까지, 개수 칸은 100,000 까지만 받는다. 전에는 단계를 여러 겹 · Deflate 로 쓴 작은 7z 하나가 목록을 읽기 전에 메모리 · CPU 를 오래 썼다. XZ for Java 를 실행 의존성에서 컴파일 의존성으로 옮겼다 (`docs/21. 파일 저장.md` §4-9-7 — 보안 점검 F2).

### 2026-12-17

- 수정: `gradle/verification-metadata.xml` 에 빠져 있던 빌드 도구용 부모 pom · bom 7개의 sha256 을 넣었다(guava-parent 33.7.1-jre · jackson-base 2.22.3 · jackson-dataformats-text 2.22.1 · 2.22.3 · junit-bom 5.10.1 · kotlinx-coroutines-bom 1.6.4 · 1.8.0). 캐시 없이 `check` 를 돌리면 의존성 확인에서 멈췄다. 값은 Maven Central 원본을 받아 계산한 sha256 과 같다.
- 보안: 업무 서버에서 옛 HMAC-SHA256 페퍼(kid 1)를 설정에서 빼고 키 파일을 지웠다. 그 페퍼로 남은 계정은 로그인이 거절되고 관리자 비밀번호 초기화로 옮긴다 (`docs/10. 암호화/04. 비밀번호 해시.md` §4-8-1).
- 변경: **시스템 설정 화면에서는 왼쪽에 업무 메뉴 대신 시스템 메뉴가 나온다** — 계정 정책 · 회원 가입 · IP 차단 · 업로드 파일 형식을 메뉴로 하나씩 연다(주소 `/system-settings/<메뉴>`, `/system-settings` 는 계정 정책). 생성 경로가 `system-settings/[[...menu]]/page.tsx` 로 바뀌었다 — 업무 프로젝트는 `./gradlew :server:generate` 로 다시 만든다 (`docs/16. 화면.md` §1-38-2).
- 추가: **첨부로 올릴 수 있는 형식을 늘리고, 시스템 설정에서 형식마다 켜고 끌 수 있게 했다** (전: jpg · png · pdf · xlsx · docx · pptx 6가지만).
  - 새 형식: hwp · hwpx · txt · log · sql · md · csv · gif · bmp · ai · eml · zip · tar · 7z · rar · ogg. 모두 기본값 켜짐이고 내려받기만 한다.
  - 시스템 설정 > 업로드 파일 형식: 형식마다 스위치 · 검사 수준을 보인다. 시스템이 판별할 수 있는 형식만 목록에 있어 실행 파일은 켤 수 없다. 바꾸면 감사 로그 `SYSTEM_SETTING_CHANGE`(`upload-type:<확장자>`).
  - 검사: 확장자와 내용 형식이 맞아야 한다. gif · bmp 는 그림으로 열리는지, 글자 파일은 0 바이트가 없는지, zip · tar · 7z 는 안의 이름 목록(실행 파일 · 다른 압축 · 폴더 밖 이름 · 암호 거절)을 본다. hwp · hwpx · ai · eml · rar · ogg 는 형식만 확인한다.
  - 첨부 패널의 파일 고르기 칸 · 안내 문구가 서버가 켠 형식을 따른다 (`POST /api/attachment-types`).
  - 새 라이브러리: Apache Commons Compress 1.28.0(Apache-2.0), XZ for Java 1.13(0BSD) — tar · 7z 목록 읽기 (`docs/13. 기술 스택.md` §1-24 · §1-25).
- 문서: 감사 로그 키 교체 주기를 **2년** 으로 정했다 — 지금 키(kid 2)는 2028-12-17 전에 바꾼다. 근거는 NIST SP 800-57 Part 1 Rev.5 §5.3.6 · Table 1 이다. 옛 키를 확인용으로 두는 기간은 감사 로그 5년 보관 때문에 NIST 권고(계산을 멈춘 뒤 3년 이하)보다 최대 2년 길다 (`docs/10. 암호화/03. 해시.md` §3-7 · §3-7-1).
- 변경: **감사 로그 키에 번호(kid)를 붙여 키를 바꿀 수 있게 했다** (전: "감사 로그 키는 바꾸지 않는다", 옛 · 새 줄을 해시 길이로만 가렸다).
  - 체인 표 · 대기 표에 `kid` 칸을 더했다 (마이그레이션 V30, 더하기만). 새 줄에 계산한 키의 kid 를 적고, 옛 줄은 적힌 kid 의 키로 확인한다. kid 가 빈 V30 전 줄은 길이로 정한다.
  - kid 는 줄을 따라 커지기만 한다 — 앞 줄보다 작으면 어긋난 것으로 본다 (옛 키로 되돌려 끼워 넣기 방지).
  - 설정: `backoffice.keys.hmac` 은 키 파일 목록, `backoffice.keys.hmac-active-kid` 로 새 줄의 키를 정한다. `hmac-legacy` 도 목록이다. 키 파일 이름은 `audit-log-hmac-sha384-kid<N>.key`, `gen-secret-key.sh hmac` 은 `--kid` 가 필수다.
  - `scripts/check/verify-audit-chain.py` 는 키 파일을 여러 개 받고 줄마다 kid 로 키를 고른다.
  - **이미 배포한 곳**: `keys/` 의 감사 로그 키에 kid 를 더한 사본(`audit-log-hmac-sha256-kid1.key` · `audit-log-hmac-sha384-kid2.key`)을 두고 설정을 `hmac-active-kid=2` 로 바꾼다 (`server/be/src/main/resources/application.properties` 참고).
- 수정: `scripts/keys/verify/JoseCheck.java` 를 HS384 로 바꿔 새 384비트 HMAC 키로 nimbus-jose-jwt 10.10 호환을 다시 확인했다 — 결론은 옛 기록과 같다 (`docs/10. 암호화/06. 키 발급.md` §3-5).
- 문서: ML-KEM-768 옛 키를 지웠으므로 1024 전 판으로 되돌리는 법을 "768 키를 새로 만든다" 로 고쳤다 (`docs/10. 암호화/05. 공개키 암호.md` §4-5).
- 보안: **해시 계열을 NSA CNSA 2.0 에 맞췄다 — HMAC-SHA256 → HMAC-SHA384, SHA-256 → SHA-384.** Argon2id · 난수 생성기는 CNSA 2.0 표에 없어 그대로 둔다.
  - 감사 로그 체인: 새 줄은 HMAC-SHA384(키 `audit-log-hmac-sha384.key`, 384비트, 16진수 96자). 옛 줄(64자)은 `backoffice.keys.hmac-legacy` 의 옛 키로 확인만 하고, 96자 줄 뒤의 64자 줄은 어긋난 것으로 본다. `scripts/check/verify-audit-chain.py` 는 옛 키를 셋째 인자로 받는다.
  - 비밀번호 페퍼: 새 해시는 HMAC-SHA384 페퍼(kid 2). 옛 페퍼는 `backoffice.keys.pepper-legacy` 로 확인만 하고 로그인에 성공하면 다시 해시한다.
  - 서비스 서버 간 API 서명 규격 **v3**(HMAC-SHA384 · 본문 SHA-384). v2 는 받지 않는다 — 연동하는 서비스 서버도 v3 로 바꿔야 한다. 회원번호 조회값은 기동할 때 다시 계산한다.
  - SHA-384 로: 세션 번호 저장값(**배포할 때 로그인 중인 세션이 모두 끊긴다**) · 1회 권한 · 임시번호 · 같은 요청 비교 · 감사 기록 본문 지문 · 유출 공지 이력 지문 · IP 위치 DB 지문.
  - 첨부: 새 칸 `bo_attachment.sha384`(마이그레이션 V29), 옛 줄은 키 정리가 채운다.
  - 키 생성: `gen-secret-key.sh` 의 hmac · pepper · service 가 HMAC-SHA384 · 384비트. 키 파일 검사가 알고리즘별 길이를 본다. 옛 키는 설정에 있어도 파일이 없으면 경고만 남긴다.
  - **이미 배포한 곳**: `keys/` 에 `audit-log-hmac-sha384.key` · `password-pepper-hmac-sha384-kid2.key`(`--kid 2`)를 만들고, 설정에 `hmac-legacy` · `pepper-legacy`(옛 키) · `pepper-active-kid=2` 를 둔다 (`server/be/src/main/resources/application.properties` 참고).
- 문서: NSA 원문 2건의 "미확인" 을 풀었다 — 원래 주소에서 받은 파일과 아카이브 사본의 SHA-256 이 일치 (`docs/10. 암호화/09` §2, 크기표 HTML 링크를 원래 주소로).
- 문서: `README.md` 주요 기능 — NSA CNSA 2.0 대조 결과(AES-256 · ML-KEM-1024 · ML-DSA-87 일치, 해시는 SHA-384 · SHA-512 요구로 불일치 — 전체 준수 아님)를 적었다.
- 문서: `README.md` 주요 기능 — 암호화 · 키 교환 · 전자서명이 NIST 양자내성 보안 등급 5 로 구성되어 있음을 적고, 해시 계열은 대상이 아님을 함께 밝혔다. 크기표 HTML 로 연결.
- 문서: `docs/10. 암호화/10. 양자내성 크기표.html` — ML-KEM · ML-DSA 크기별 보안 등급과 키 · 암호문 · 서명 바이트 표, NIST · CNSA 2.0 비교, 출처 (세로 문서, 외부 요청 없음).
- 변경: 전자서명 키를 **ML-DSA-65 → ML-DSA-87** 로 올렸다 — 키 교환 ML-KEM-1024 와 같은 보안 등급 5 (사용자 결정). `scripts/keys/gen-keypair.sh dsa` · 문서. 서버 코드는 전자서명을 쓰지 않아 영향받는 키 · 데이터가 없다. FIPS provider 로 만들어 서명 · 검증 통과(서명 4627바이트 · 공개 키 2592바이트).
- 문서: `docs/10. 암호화/09. 양자내성 기준 출처.md` §1-7 ~ 1-9 — ML-DSA 의 크기별 보안 등급 · 키 · 서명 바이트(FIPS 204 · IR 8547, JDK 로 재어 같음), NIST 의 크기 기본 권고가 없다는 사실, FIPS 모듈의 ML-KEM · ML-DSA 승인 범위.
- 변경: 키 파일 이름에 알고리즘과 길이를 넣는다 — `용도-알고리즘-길이[-kid번호].key` (`docs/10. 암호화/08. 키 사용.md` §1-9). `personal-data-aes-256-kid1.key` · `db-backup-aes-256-kid1.key` · `upload-file-aes-256-kid1.key` · `audit-log-hmac-sha256.key` · `password-pepper-hmac-sha256.key` · `service-api-hmac-sha256.key` · `login-kem-1024.key` · `.pub`. 서버 설정 · 기본값 · 템플릿 · 배포 스크립트 · 시험 · 문서를 함께 바꿨다. **이미 배포한 곳은 `keys/` 의 파일 이름을 위처럼 바꿔야 기동한다** — 키 내용은 그대로다. 이 판 전으로 되돌릴 때는 옛 이름으로 돌려놓는다 (`docs/10. 암호화/05. 공개키 암호.md` §4-5).
- 문서: `README.md` §6-1 키 표에 키 길이 칸을 더하고, 빠져 있던 선택 키 `service-api-hmac.key` 줄을 넣었다. 길이는 스크립트 값과 만든 키로 쟀다.
- 문서: `docs/10. 암호화/09. 양자내성 기준 출처.md` — NIST(FIPS 203 §8 · IR 8547 정식판: ML-KEM-768 기본 권고)와 NSA CNSA 2.0(ML-KEM-1024 · ML-DSA-87 · AES-256 · SHA-384/512) 원문 인용과 출처, 이 시스템과 대조. NSA 원문은 원래 주소가 자동 접근을 막아 인터넷 아카이브 사본(SHA-256 기록)으로 확인했다. `05. 공개키 암호.md` §4 · README 가 이 문서를 가리킨다.
- 문서: FIPS 인증서 #5586 의 ML-KEM 승인 범위를 확인했다 — CAVP A9077 의 KeyGen · EncapDecap 이 ML-KEM-512 · 768 · 1024 를 모두 포함한다 (`docs/10. 암호화/06. 키 발급.md`).
- 보안: 로그인 · 가입 봉투의 키 교환을 **ML-KEM-768 → ML-KEM-1024** 로 올렸다 (NSA 2026-12-02 권고 · CNSA 2.0, `docs/10. 암호화/05. 공개키 암호.md` §4, 사용자 결정). 서버는 JCA 이름 `ML-KEM-1024` 로 읽어 다른 크기의 키 파일을 기동 때 거절한다. 화면은 `ml_kem1024`, 캡슐화 키 · 암호문 1568바이트. 키 생성 스크립트 · 샘플 스크립트 · 시험 · CBOM 등급(3 → 5)을 함께 바꿨다. **배포한 곳은 `keys/login-kem.key` · `.pub` 를 `scripts/keys/gen-keypair.sh kem keys/login-kem` 으로 새로 만들어야 기동한다** — 저장된 데이터를 푸는 키가 아니라 DB · 첨부 · 세션에는 영향이 없다.
- 문서: `docs/10. 암호화/05. 공개키 암호.md` §4 — 미국 NSA 2026-12-02 권고(CNSA 2.0, 키 교환 ML-KEM-1024)와 출처 · 확인 상태. `README.md` 키 표에서 연결.
- 보안: 가입 요청의 ID 칸 값이 ID 형식이 아니면 감사 기록에 `<ID 형식 아님>` 으로 남긴다 — ID 칸에 비밀번호를 친 실수가 지울 수 없는 기록에 남던 것(로그인 · 최초 등록은 이미 그랬다). 회귀 시험 `PentestCoreTest` P09.
- 문서: `docs/03. 로그인.md` §5-14-1 에 봉투의 한계(응답을 바꿀 수 있는 중간 장치는 막지 못한다 — HTTPS 인증서 확인으로만 막는다)를 적었다.
- 보안: 처리기에 닿기 전에 거절된 가입 요청(따옴표 없는 숫자 · 같은 요청)의 감사 기록에 이름이 평문으로 남던 것을 고쳤다. 봉투로 받으면서 받는 본문에 `name` 칸이 없어져 가릴 칸을 찾지 못했다 — 받는 본문에 `@PiiAlso(SignupRequest::class)` 를 붙여 봉투 안 칸도 가린다. 회귀 시험 `PentestCoreTest` P09.
- 보안: 회원 가입 요청의 사번 · 이름 · 부서 코드 · 요청 사유를 ML-KEM-768 + AES-256-GCM 봉투(1회용 번호 포함)로 보낸다. ID 는 로그인처럼 봉투 밖. 평문으로 보낸 옛 형식은 400 으로 거절한다. 감사 기록에는 연 내용을 남기고 이름은 가린다 (`docs/06. 사용자 관리.md` §5-8).
- 수정: 모의해킹 시험의 가입 경로 3곳(높은 등급 끼워 넣기 · 감사 기록의 이름 가리기 · 대기 한도 채우기)이 가입 기능이 꺼진 상태라 확인 없이 넘어가고 있었다. 가입 기능을 켜고 시험하며, 받지 않으면 실패한다. 함께 드러난 낡은 기대값(있는 ID 의 가입 요청은 쌓이지 않는다 → 똑같이 쌓인다, §5-2)을 고쳤다.
- 문서: `docs/03. 로그인.md` §5-14-1 봉투를 쓰는 API 표를 코드와 맞췄다(5줄 → 11줄).

### 2026-12-16

- 문서: `README.md` §6-1 페퍼 키 줄에 페퍼(HMAC-SHA256) → Argon2id 순서를 적었다.
- 문서: `README.md` §6-1 키 종류와 역할 — 키 7개 파일마다 알고리즘 · 역할 · 잃으면 생기는 일.
- 문서: `README.md` 를 소개 · 주요 기능 · 문서 · 준비 · 소스 가져오기 · 키 생성 · 빌드 · 배포 · 실행 단계로 나눴다.
- 추가: 저장소 맨 위 `README.md` — 설치 · 실행 방법과 예시 화면 3장(`docs/images/`).
- 추가: 이 변경 기록(`CHANGELOG.md`).
- 수정: `scripts/keys/gen-secret-key.sh` 에 실행 권한이 없어, 문서대로 실행하면 `permission denied` 로 멈췄다 (`2b416cf`).
- 수정: 처음 배포(DB 도 앞 판도 없음)에서 `server/bin/release.sh deploy` 가 백업할 DB 가 없어 멈췄다. 이제 이때만 백업을 건너뛴다 (`2b416cf`).
- 추가: 공개 저장소 첫 커밋 — 공통 라이브러리 · 코드 생성기 · 업무 서버 · 문서 (`277ce92`).
