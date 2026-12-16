# backoffice-builder

금융권 기준(접근 통제 · 감사 로그 · 개인정보 가리기 · 암호화)을 갖춘 업무 관리 백오피스와, 업무 화면을 정의 파일(YAML)에서 만들어 주는 코드 생성기다.

| 대시보드 | 업무 화면 (고객 관리 — 개인정보는 가려서 보인다) |
|---|---|
| ![대시보드](docs/images/readme-02-dashboard.webp) | ![고객 관리](docs/images/readme-03-customer-list.webp) |

| 폴더 | 내용 |
|---|---|
| `core/` | 공통 라이브러리(BE: Kotlin · Spring Boot, FE: Next.js) · 코드 생성기 |
| `server/` | 업무 서버 — BE(포트 8280) · FE(포트 3200) |
| `scripts/` | 키 만들기 · 검사 · 샘플 데이터 |
| `docs/` | 설계 · 규칙 문서 — [`docs/00. 목차.md`](docs/00.%20목차.md) |

## 1. 준비

| 항목 | 확인 |
|---|---|
| JDK 25 | `java -version` 이 `25.x` |
| Node.js 26 | `node -v` |
| FIPS OpenSSL 3.5.9 (키 만들 때만) | 만드는 법: [`scripts/00. README.md`](scripts/00.%20README.md) §1-1 |

## 2. 설치

```bash
git clone https://github.com/ArronJo/backoffice-builder.git
cd backoffice-builder

# 키 만들기 — 저장소에 키는 없다. 각자 만든다
export OPENSSL="$HOME/.local/openssl-3.5.9-fips/bin/openssl"
mkdir -p keys && chmod 700 keys
scripts/keys/gen-secret-key.sh aes --kid 1 keys/personal-data-aes-1.key
scripts/keys/gen-secret-key.sh backup --kid 1 keys/db-backup-aes-1.key
scripts/keys/gen-secret-key.sh upload --kid 1 keys/upload-file-aes-1.key
scripts/keys/gen-secret-key.sh hmac keys/audit-log-hmac.key
scripts/keys/gen-secret-key.sh pepper keys/password-pepper.key
scripts/keys/gen-keypair.sh kem keys/login-kem
```

`ls keys` 에 파일 7개가 보이면 된다.

빌드 · 시험 (선택 — 몇 분 걸린다):

```bash
(cd core && ./gradlew check)
```

마지막 줄이 `BUILD SUCCESSFUL` 이면 된다.

## 3. 실행

```bash
cd server
bin/release.sh build && bin/release.sh deploy
```

마지막 줄이 `[release] 배포했습니다 — <판>` 이면 BE · FE 가 떠 있다.

### 3-1. 처음 로그인 — 최고 관리자(primary-owner) 등록

DB 가 비어 있으면 로그인 화면에 등록 팝업이 뜬다. 팝업에 넣을 임시번호는 서버 로그에 있다.

```bash
grep "최초 등록 임시번호" logs/server.log | tail -1
```

브라우저로 `http://127.0.0.1:3200/login` 을 열고 임시번호 · ID · 비밀번호 · 사번 · 이름을 넣는다.

![최초 등록](docs/images/readme-01-first-registration.webp)

### 3-2. 샘플 데이터 (선택)

저장소 맨 위에서 실행한다. 방금 만든 ID · 비밀번호를 묻는다. 고객 개인정보는 가짜 값이다.

```bash
node scripts/data/seed-sample.mjs --url http://127.0.0.1:3200 --only customer,board
```

### 3-3. 종료

```bash
bin/fe-ctl.sh stop && bin/be-ctl.sh stop
```

## 4. 더 보기

| 하려는 것 | 문서 |
|---|---|
| 서버 명령 전체 (`start` · `status` · `tail`, 잠긴 관리자 풀기 등) | [`server/00. README.md`](server/00.%20README.md) |
| 코드를 고친 뒤 다시 배포 · 되돌리기 | [`docs/25. 배포.md`](docs/25.%20배포.md) |
| 새 업무 화면 만들기 | [`docs/18. 업무 프로젝트 시작.md`](docs/18.%20업무%20프로젝트%20시작.md) |
| 포트 바꾸기 | `server/bin/lib/ports.sh` |
