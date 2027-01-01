# backoffice-builder

[![JDK 25](https://img.shields.io/badge/JDK-25-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/) [![Node.js 26](https://img.shields.io/badge/Node.js-26-5FA04E?logo=nodedotjs&logoColor=white)](https://nodejs.org/) [![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/) [![Spring Boot](https://img.shields.io/badge/Spring_Boot-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot) [![Next.js](https://img.shields.io/badge/Next.js-000000?logo=nextdotjs&logoColor=white)](https://nextjs.org/) [![SQLite](https://img.shields.io/badge/SQLite-003B57?logo=sqlite&logoColor=white)](https://www.sqlite.org/) [![Apache Tomcat](https://img.shields.io/badge/Apache_Tomcat-F8DC75?logo=apachetomcat&logoColor=black)](https://tomcat.apache.org/) [![Last commit](https://img.shields.io/github/last-commit/ArronJo/backoffice-builder)](https://github.com/ArronJo/backoffice-builder/commits/main) [![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**한국어** | [English](README.en.md)

## 1. 소개

금융권 보안 기준(접근 통제 · 감사 로그 · 개인정보 가리기 · 암호화)을 갖춘 업무 관리 백오피스와, 업무 화면을 정의 파일(YAML)에서 만들어 주는 코드 생성기다. 보안 정책은 공통 라이브러리에 두고, 업무 화면은 생성된 코드가 그 라이브러리를 불러 쓴다. 업무 코드가 라이브러리를 거치지 않고 정책을 건너뛰는 것은 빌드 검사가 막는다 (`docs/14. 빌더 구조.md` §4).

| 대시보드 | 업무 화면 (고객 관리 — 개인정보는 가려서 보인다) |
|---|---|
| ![대시보드](docs/images/readme-02-dashboard.webp) | ![고객 관리](docs/images/readme-03-customer-list.webp) |

| 폴더 | 내용 |
|---|---|
| `core/` | 공통 라이브러리(BE: Kotlin · Spring Boot, FE: Next.js) · 코드 생성기 |
| `server/` | 업무 서버 — BE(포트 8280) · FE(포트 3200) |
| `scripts/` | 키 만들기 · 검사 · 샘플 데이터 |
| `docs/` | 설계 · 규칙 문서 |

서버 구성: 화면 서버(Next.js) → BE(Spring Boot · 내장 Tomcat, `127.0.0.1` 에서만 받음) → DB(SQLite). 운영에서는 화면 서버 앞에 프록시(nginx 등)를 둔다 — 지금 로컬 구성에는 없다 (`docs/25. 배포.md` §6, `docs/13. 기술 스택.md` §1-3).

## 2. 주요 기능

| 기능 | 내용 | 문서 |
|---|---|---|
| 접근 통제 | 접속 허용 IP 목록, 자동 IP 차단(짧은 시간 반복 요청 · 로그인 실패 등), 차단 IP 관리 | `docs/01` |
| 로그인 · 세션 | 비밀번호를 ML-KEM 키 교환으로 감싸 전달, 30분 유휴 · 6시간 최대 세션, 동시 로그인 차단, 평소와 다른 로그인 알림 | `docs/03` |
| 비밀번호 · 계정 | 8 ~ 64자 네 종류 조합, 재사용 금지, Argon2id + 페퍼 저장, 30일 미사용 표시 · 90일 자동 잠금, 등급별 권한 | `docs/04` · `docs/05` · `docs/06` |
| 개인정보 | 전부 암호화해 저장, 화면 · 로그에서 가려서 표시, 원문 보기는 결재로 받은 권한 + 비밀번호 재입력 | `docs/07` · `docs/08` |
| 감사 로그 | 누가 · 언제 · 무엇을 남기고, HMAC 체인으로 지우거나 고치면 드러난다 | `docs/09. 감사 로그/` |
| 암호화 | **NIST 양자내성 보안 등급 5(AES-256 수준)** 로 구성 — 대칭 암호 AES-256-GCM, 키 교환 ML-KEM-1024, 전자서명 ML-DSA-87. 키 ID(kid)로 키 교체. 해시 계열은 2026-12-17 부터 HMAC-SHA384 · SHA-384 를 쓴다(전: HMAC-SHA256 · SHA-256) — CBOM 표시: SHA-384 등급 4, HMAC-SHA384 미지정. **NSA CNSA 2.0**(미국 국가안보시스템 기준)과 대조하면 AES-256 · ML-KEM-1024 · ML-DSA-87 · SHA-384 는 CNSA 2.0 의 표와 일치한다. 비밀번호 저장 방식 Argon2id 는 CNSA 2.0 의 표에 없어 그대로 쓰고, 2026-12-17 전에 만든 감사 로그 줄 · 비밀번호 저장값을 확인하려고 옛 HMAC-SHA256 키를 확인용으로만 남겨 둔다 ([출처](docs/10.%20암호화/09.%20양자내성%20기준%20출처.md)) | `docs/10. 암호화/` · [크기표](docs/10.%20암호화/10.%20양자내성%20크기표.html) |
| 첨부 파일 | 파일마다 키를 따로 두는 암호화 저장, 형식 · 크기 검사, PDF 능동 내용 검사 · 다시 저장 | `docs/21` |
| 공지 | BO · 서비스 공지(긴급 팝업), 서비스 차단 공지, 개인정보 유출 공지(대상자 · 통지 기록, 서비스 서버 간 서명 API) | `docs/22` · `docs/24. 개인정보 유출 공지/` |
| 결재 · 대시보드 | 권한 요청 결재, 등급별 대시보드 · 업무 카드 꾸미기 | `docs/16` |
| 코드 생성기 | YAML 정의 → BE API · FE 화면 · 메뉴 생성, 다시 생성해도 손으로 고친 확장 파일은 보존 | `docs/14` · `docs/18` |
| 백업 · 배포 | 암호화 DB 백업, 운영 판 만들기 · 배포(직전 백업 · 실패 시 자동 복귀) · 되돌리기 | `docs/12` · `docs/25` |
| 품질 검사 | 정적 검사 · 알려진 취약점 검사, SBOM · CBOM · 오픈소스 고지 자동 생성 | `docs/15` · `docs/19` |

## 3. 문서

| 하려는 것 | 문서 |
|---|---|
| 전체 문서 목록 | [`docs/00. 목차.md`](docs/00.%20목차.md) |
| 서버 명령 전체 (`start` · `status` · `tail`, 잠긴 관리자 풀기 등) | [`server/00. README.md`](server/00.%20README.md) |
| 키 · 검사 · 샘플 데이터 스크립트 | [`scripts/00. README.md`](scripts/00.%20README.md) |
| 코드를 고친 뒤 다시 배포 · 되돌리기 | [`docs/25. 배포.md`](docs/25.%20배포.md) |
| 새 업무 화면 만들기 | [`docs/18. 업무 프로젝트 시작.md`](docs/18.%20업무%20프로젝트%20시작.md) |
| 바뀐 것 | [`CHANGELOG.md`](CHANGELOG.md) |

## 4. 준비 (요구사항)

| 항목 | 확인 |
|---|---|
| JDK 25 | `java -version` 이 `25.x` |
| Node.js 26 | `node -v` |
| FIPS OpenSSL 3.5.9 (키 생성에만) | 만드는 법: [`scripts/00. README.md`](scripts/00.%20README.md) §1-1 |
| 비어 있는 포트 8280 · 3200 | 바꾸려면 `server/bin/lib/ports.sh` |

## 5. 소스 가져오기

```bash
git clone https://github.com/ArronJo/backoffice-builder.git
cd backoffice-builder
```

## 6. 키 생성

저장소에 키는 없다. 각자 만든다. 저장소 맨 위에서 실행한다.

```bash
export OPENSSL="$HOME/.local/openssl-3.5.9-fips/bin/openssl"
mkdir -p keys && chmod 700 keys
scripts/keys/gen-secret-key.sh aes --kid 1 keys/personal-data-aes-256-kid1.key
scripts/keys/gen-secret-key.sh backup --kid 1 keys/db-backup-aes-256-kid1.key
scripts/keys/gen-secret-key.sh upload --kid 1 keys/upload-file-aes-256-kid1.key
scripts/keys/gen-secret-key.sh hmac --kid 2 keys/audit-log-hmac-sha384-kid2.key
scripts/keys/gen-secret-key.sh pepper --kid 2 keys/password-pepper-hmac-sha384-kid2.key
scripts/keys/gen-keypair.sh kem keys/login-kem-1024
```

`ls keys` 에 파일 7개가 보이면 된다.

### 6-1. 키 종류와 역할

| 파일 | 알고리즘 | 키 길이 | 역할 | 잃으면 |
|---|---|---|---|---|
| `personal-data-aes-256-kid1.key` | AES-256-GCM | 256비트 (32바이트) | DB 에 저장하는 개인정보(주민등록번호 · 연락처 등)를 암호화한다 | 저장된 개인정보를 읽을 수 없다 |
| `db-backup-aes-256-kid1.key` | AES-256-GCM | 256비트 (32바이트) | DB 백업 파일(`backups/*.db.enc`)을 암호화한다. 개인정보 키와 일부러 나눴다 | 백업으로 되살릴 수 없다 |
| `upload-file-aes-256-kid1.key` | AES-256-GCM | 256비트 (32바이트) | 첨부 파일은 파일마다 새 키(파일 키, 역시 256비트)로 암호화하고, 이 키가 그 파일 키와 파일 이름을 감싼다 | 첨부 파일을 열 수 없다 |
| `audit-log-hmac-sha384-kid2.key` | HMAC-SHA384 | 384비트 (48바이트) | 감사 로그를 한 줄씩 앞 줄과 사슬로 묶는다. 누가 지우거나 고치면 검증에서 드러난다. 키 번호(kid)를 붙여 바꿀 수 있다 — 바꿔도 옛 키는 그 줄이 지워질 때까지 둔다 ([`docs/10. 암호화/03. 해시.md`](docs/10.%20암호화/03.%20해시.md) §3) | 감사 로그가 고쳐지지 않았음을 증명할 수 없다 |
| `password-pepper-hmac-sha384-kid2.key` | HMAC-SHA384 | 384비트 (48바이트) | 비밀번호를 저장할 때 ① 이 키로 HMAC-SHA384 를 계산하고 ② 그 결과를 Argon2id 로 해시해 DB 에 둔다 — 저장값 = Argon2id( base64( HMAC-SHA384(페퍼, 비밀번호) ) ). 페퍼는 서버만 알아서, DB 가 새어도 비밀번호를 대입해 맞혀 보기 어렵다 | 모든 계정이 로그인할 수 없다 — primary-owner 는 비상 재설정(`server/bin/primary-owner.sh reset`), 나머지는 관리자 초기화로 비밀번호를 다시 정한다 |
| `login-kem-1024.key` · `login-kem-1024.pub` | ML-KEM-1024 (양자 내성 키 교환) | 공개 키(캡슐화 키) 1568바이트 · 비공개 키(역캡슐화 키) 3168바이트 + 시드 64바이트. 보안 등급 5 (AES-256 수준) | 로그인 · 가입 화면이 공개 키(`.pub`)로 비밀값을 감싸 비밀번호 · 개인정보를 암호화해 보내고, 서버가 비공개 키(`.key`)로 푼다 | 다시 만들면 된다 — 저장된 데이터를 풀 때 쓰지 않는다 |
| `service-api-hmac-sha384.key` (선택) | HMAC-SHA384 | 384비트 (48바이트) | 서비스 서버 간 API(개인정보 유출 공지 조회)의 서명과 회원번호 조회값. 서비스 서버와 같은 키를 나눠 갖는다 — `scripts/keys/gen-secret-key.sh service keys/service-api-hmac-sha384.key` ([`docs/24. 개인정보 유출 공지/02. 서비스 서버 API.md`](docs/24.%20개인정보%20유출%20공지/02.%20서비스%20서버%20API.md) §2-3) | 서비스 서버 연동 API 가 모두 거절된다. 없으면 서버는 뜨고 이 API 만 막힌다 |

- 키 길이 — 비밀키는 키 생성 스크립트의 값(AES `bytes=32`, HMAC `bytes=48`)이고, 만든 키 파일의 `k` 를 풀어 잰 길이와 같다. ML-KEM 은 키 생성 스크립트가 찍는 공개 키 원본 길이(`원본 1568바이트`)와 비공개 키 파일의 구조(`openssl asn1parse` — 시드 64 + 역캡슐화 키 3168)로 쟀다 (2026-12-17).
- 옛 키 — 2026-12-17 전부터 돌던 서버는 `audit-log-hmac-sha256-kid1.key`(설정 `backoffice.keys.hmac-legacy`)를 그대로 둔다. 옛 페퍼 `password-pepper-hmac-sha256.key`(설정 `backoffice.keys.pepper-legacy`)는 그 페퍼로 남은 계정이 있을 때만 둔다. 그 전에 만든 감사 로그 줄 · 비밀번호 저장값을 **확인만** 한다 — 새 값은 만들지 않는다 ([`docs/10. 암호화/03. 해시.md`](docs/10.%20암호화/03.%20해시.md) §3-1-1 · [`04. 비밀번호 해시.md`](docs/10.%20암호화/04.%20비밀번호%20해시.md) §4-8). 새로 시작한 서버에는 옛 키가 없어도 된다 — 설정에 적혀 있어도 파일이 없으면 기동 로그에 `옛 HMAC-SHA256 키 없음` 경고만 남기고 뜬다.
- ML-KEM 크기 — NIST 의 기본 권고는 768, 미국 NSA(CNSA 2.0)는 1024 를 요구한다. 2026-12-17 1024 로 올렸다 ([`docs/10. 암호화/09. 양자내성 기준 출처.md`](docs/10.%20암호화/09.%20양자내성%20기준%20출처.md)).
- 파일 이름 끝의 `-kid1` · `-kid2` 는 키 ID(`--kid`)다. 업무 서버 설정이 감사 로그 키 · 페퍼를 kid 2 로 읽으므로(kid 1 은 2026-12-17 전의 옛 키 자리) 위 명령도 `--kid 2` 로 만든다. 키를 바꿀 때는 새 번호로 새 파일을 만든다 — 옛 데이터는 옛 키 ID 로 풀린다 ([`docs/10. 암호화/06. 키 발급.md`](docs/10.%20암호화/06.%20키%20발급.md) §3-6).
- 키와 DB · `uploads/` 는 짝이다. 다른 PC 로 옮길 때 함께 옮기고, 새로 시작할 때는 함께 새로 만든다.
- 파일이 없거나(선택 키 제외), 권한이 소유자 밖에 열려 있거나, 다른 용도의 키를 넣으면 서버가 기동하지 않는다 ([`docs/10. 암호화/08. 키 사용.md`](docs/10.%20암호화/08.%20키%20사용.md) §1-8).
- `keys/` 는 저장소에 올리지 않는다 (`.gitignore`). 서버가 읽는 경로는 `server/be/src/main/resources/application.properties` 의 `backoffice.keys.*`.

## 7. 빌드

```bash
(cd core && ./gradlew check)       # 정적 검사 · 시험 (몇 분 걸린다) — 마지막 줄 BUILD SUCCESSFUL
(cd server && bin/release.sh build)  # 운영 판 — 마지막 줄 [release] 띄우려면: bin/release.sh deploy
```

첫 줄은 선택이다. 둘째 줄이 `releases/<판>/` 에 BE · FE · SBOM 을 묶는다.

## 8. 배포

```bash
cd server
bin/release.sh deploy
```

마지막 줄이 `[release] 배포했습니다 — <판>` 이면 BE · FE 가 떠 있다. 처음에는 DB 가 없어 백업을 건너뛰고, 서버가 DB 를 만든다.

## 9. 실행

`server` 폴더에서 실행한다.

### 9-1. 처음 로그인 — 최고 관리자(primary-owner) 등록

DB 가 비어 있으면 로그인 화면에 등록 팝업이 뜬다. 팝업에 넣을 임시번호는 서버 로그에 있다.

```bash
grep "최초 등록 임시번호" logs/server.log | tail -1
```

브라우저로 `http://127.0.0.1:3200/login` 을 열고 임시번호 · ID · 비밀번호 · 사번 · 이름을 넣는다.

![최초 등록](docs/images/readme-01-first-registration.webp)

### 9-2. 샘플 데이터 (선택)

방금 만든 ID · 비밀번호를 묻는다. 고객 개인정보는 가짜 값이다.

```bash
node ../scripts/data/seed-sample.mjs --url http://127.0.0.1:3200 --only customer,board
```

### 9-3. 멈추기 · 다시 띄우기

```bash
bin/fe-ctl.sh stop && bin/be-ctl.sh stop                         # 멈추기
bin/be-ctl.sh start --no-tail && bin/fe-ctl.sh start --no-tail   # 다시 띄우기 (마지막 배포 판)
```
