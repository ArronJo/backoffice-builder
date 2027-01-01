# backoffice-builder

[![JDK 25](https://img.shields.io/badge/JDK-25-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/) [![Node.js 26](https://img.shields.io/badge/Node.js-26-5FA04E?logo=nodedotjs&logoColor=white)](https://nodejs.org/) [![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/) [![Spring Boot](https://img.shields.io/badge/Spring_Boot-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot) [![Next.js](https://img.shields.io/badge/Next.js-000000?logo=nextdotjs&logoColor=white)](https://nextjs.org/) [![SQLite](https://img.shields.io/badge/SQLite-003B57?logo=sqlite&logoColor=white)](https://www.sqlite.org/) [![Apache Tomcat](https://img.shields.io/badge/Apache_Tomcat-F8DC75?logo=apachetomcat&logoColor=black)](https://tomcat.apache.org/) [![Last commit](https://img.shields.io/github/last-commit/ArronJo/backoffice-builder)](https://github.com/ArronJo/backoffice-builder/commits/main) [![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[한국어](README.md) | **English**

> The design documents under `docs/` are written in Korean. Commands, log strings and file names below are kept exactly as the system uses them.

## 1. Overview

A back-office for business administration built to financial-sector security standards (access control, audit logging, personal data masking, encryption), plus a code generator that builds business screens from definition files (YAML). Security policies live in a shared library, and generated business code calls into that library. A build check blocks business code that bypasses the library to skip a policy (`docs/14. 빌더 구조.md` §4).

| Dashboard | Business screen (customer management — personal data is masked) |
|---|---|
| ![Dashboard](docs/images/readme-02-dashboard.webp) | ![Customer management](docs/images/readme-03-customer-list.webp) |

| Folder | Contents |
|---|---|
| `core/` | Shared library (BE: Kotlin · Spring Boot, FE: Next.js) · code generator |
| `server/` | Business server — BE (port 8280) · FE (port 3200) |
| `scripts/` | Key generation · checks · sample data |
| `docs/` | Design and rule documents (Korean) |

Server layout: screen server (Next.js) → BE (Spring Boot · embedded Tomcat, listens on `127.0.0.1` only) → DB (SQLite). In production, put a reverse proxy (nginx, etc.) in front of the screen server — the current local setup has none (`docs/25. 배포.md` §6, `docs/13. 기술 스택.md` §1-3).

## 2. Features

| Feature | Details | Docs |
|---|---|---|
| Access control | Allowed IP list, automatic IP blocking (rapid repeated requests, login failures, etc.), blocked IP management | `docs/01` |
| Login · session | Password sent wrapped with an ML-KEM key exchange, 30-minute idle · 6-hour maximum session, concurrent login blocking, unusual login alerts | `docs/03` |
| Password · account | 8–64 characters from four character classes, no reuse, stored as Argon2id + pepper, inactive flag at 30 days · automatic lock at 90 days, role-based permissions | `docs/04` · `docs/05` · `docs/06` |
| Personal data | Encrypted at rest, masked on screen and in logs; viewing the original requires an approved permission plus password re-entry | `docs/07` · `docs/08` |
| Audit log | Records who, when and what; an HMAC chain exposes any deletion or tampering | `docs/09. 감사 로그/` |
| Encryption | Configured for **NIST post-quantum security category 5 (AES-256 level)** — symmetric AES-256-GCM, key exchange ML-KEM-1024, signatures ML-DSA-87. Keys rotate by key ID (kid). Hashing uses HMAC-SHA384 · SHA-384 since 2026-12-17 (previously HMAC-SHA256 · SHA-256) — CBOM: SHA-384 category 4, HMAC-SHA384 unspecified. Compared against **NSA CNSA 2.0**, AES-256 · ML-KEM-1024 · ML-DSA-87 · SHA-384 match its table. Argon2id (password storage) is not in the CNSA 2.0 table and is kept as is; the old HMAC-SHA256 key is retained for verification only, to check audit log lines and password hashes created before 2026-12-17 ([sources](docs/10.%20암호화/09.%20양자내성%20기준%20출처.md)) | `docs/10. 암호화/` · [size table](docs/10.%20암호화/10.%20양자내성%20크기표.html) |
| Attachments | Encrypted storage with a separate key per file, format · size checks, PDF active content checks · re-saving | `docs/21` |
| Notices | BO · service notices (urgent popups), service outage notices, personal data breach notices (affected users · notification records, signed server-to-server API) | `docs/22` · `docs/24. 개인정보 유출 공지/` |
| Approval · dashboard | Permission request approval, role-based dashboards · customizable business cards | `docs/16` |
| Code generator | YAML definition → BE API · FE screens · menus; hand-edited extension files survive regeneration | `docs/14` · `docs/18` |
| Backup · release | Encrypted DB backups, building and deploying a release (backup right before deploy · automatic rollback on failure) · rollback | `docs/12` · `docs/25` |
| Quality checks | Static analysis · known vulnerability scanning, automatic SBOM · CBOM · open source notices | `docs/15` · `docs/19` |

## 3. Documents

| To do | Document |
|---|---|
| Full document list | [`docs/00. 목차.md`](docs/00.%20목차.md) |
| All server commands (`start` · `status` · `tail`, unlocking a locked admin, etc.) | [`server/00. README.md`](server/00.%20README.md) |
| Key · check · sample data scripts | [`scripts/00. README.md`](scripts/00.%20README.md) |
| Redeploy after code changes · roll back | [`docs/25. 배포.md`](docs/25.%20배포.md) |
| Create a new business screen | [`docs/18. 업무 프로젝트 시작.md`](docs/18.%20업무%20프로젝트%20시작.md) |
| Changes | [`CHANGELOG.md`](CHANGELOG.md) |

## 4. Requirements

| Item | Check |
|---|---|
| JDK 25 | `java -version` shows `25.x` |
| Node.js 26 | `node -v` |
| FIPS OpenSSL 3.5.9 (key generation only) | How to build: [`scripts/00. README.md`](scripts/00.%20README.md) §1-1 |
| Free ports 8280 · 3200 | To change: `server/bin/lib/ports.sh` |

## 5. Get the source

```bash
git clone https://github.com/ArronJo/backoffice-builder.git
cd backoffice-builder
```

## 6. Generate keys

The repository contains no keys. Each installation creates its own. Run from the repository root.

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

Done when `ls keys` shows 7 files.

### 6-1. Keys and their roles

| File | Algorithm | Key length | Role | If lost |
|---|---|---|---|---|
| `personal-data-aes-256-kid1.key` | AES-256-GCM | 256 bits (32 bytes) | Encrypts personal data stored in the DB (resident registration numbers, contact details, etc.) | Stored personal data can no longer be read |
| `db-backup-aes-256-kid1.key` | AES-256-GCM | 256 bits (32 bytes) | Encrypts DB backup files (`backups/*.db.enc`). Deliberately separate from the personal data key | Backups cannot be restored |
| `upload-file-aes-256-kid1.key` | AES-256-GCM | 256 bits (32 bytes) | Each attachment is encrypted with its own new key (file key, also 256 bits); this key wraps that file key and the file name | Attachments cannot be opened |
| `audit-log-hmac-sha384-kid2.key` | HMAC-SHA384 | 384 bits (48 bytes) | Chains each audit log line to the previous one, so deletion or tampering shows up on verification. Rotatable by key ID (kid) — after rotation the old key is kept until its lines are deleted ([`docs/10. 암호화/03. 해시.md`](docs/10.%20암호화/03.%20해시.md) §3) | Audit log integrity can no longer be proven |
| `password-pepper-hmac-sha384-kid2.key` | HMAC-SHA384 | 384 bits (48 bytes) | When storing a password, ① compute HMAC-SHA384 with this key, then ② hash the result with Argon2id and store it — stored value = Argon2id( base64( HMAC-SHA384(pepper, password) ) ). Only the server knows the pepper, so guessing passwords from a leaked DB is hard | No account can log in — primary-owner uses the emergency reset (`server/bin/primary-owner.sh reset`), others get their password reset by an administrator |
| `login-kem-1024.key` · `login-kem-1024.pub` | ML-KEM-1024 (post-quantum key exchange) | Public key (encapsulation key) 1568 bytes · private key (decapsulation key) 3168 bytes + 64-byte seed. Security category 5 (AES-256 level) | Login · sign-up screens wrap a secret with the public key (`.pub`) to encrypt passwords and personal data; the server unwraps it with the private key (`.key`) | Just regenerate — not used to decrypt stored data |
| `service-api-hmac-sha384.key` (optional) | HMAC-SHA384 | 384 bits (48 bytes) | Signatures and member number lookup values for the server-to-server API (personal data breach notice lookup). Shared with the service server — `scripts/keys/gen-secret-key.sh service keys/service-api-hmac-sha384.key` ([`docs/24. 개인정보 유출 공지/02. 서비스 서버 API.md`](docs/24.%20개인정보%20유출%20공지/02.%20서비스%20서버%20API.md) §2-3) | All service server API calls are rejected. Without it the server still starts and only this API is blocked |

- Key length — secret keys use the key generation script's values (AES `bytes=32`, HMAC `bytes=48`), matching the decoded length of `k` in the generated key file. ML-KEM sizes were measured from the raw public key length printed by the key generation script (`원본 1568바이트`) and the private key file structure (`openssl asn1parse` — seed 64 + decapsulation key 3168) (2026-12-17).
- Old keys — servers running since before 2026-12-17 keep `audit-log-hmac-sha256-kid1.key` (setting `backoffice.keys.hmac-legacy`). The old pepper `password-pepper-hmac-sha256.key` (setting `backoffice.keys.pepper-legacy`) is kept only while accounts still use it. They **verify only** audit log lines and password hashes created before then — no new values are produced ([`docs/10. 암호화/03. 해시.md`](docs/10.%20암호화/03.%20해시.md) §3-1-1 · [`04. 비밀번호 해시.md`](docs/10.%20암호화/04.%20비밀번호%20해시.md) §4-8). A freshly started server does not need the old keys — if the setting names a missing file, the server starts with only an `옛 HMAC-SHA256 키 없음` warning in the startup log.
- ML-KEM size — NIST's default recommendation is 768; NSA (CNSA 2.0) requires 1024. Raised to 1024 on 2026-12-17 ([`docs/10. 암호화/09. 양자내성 기준 출처.md`](docs/10.%20암호화/09.%20양자내성%20기준%20출처.md)).
- The `-kid1` · `-kid2` suffix is the key ID (`--kid`). The business server reads the audit log key and pepper as kid 2 (kid 1 is the slot for the pre-2026-12-17 keys), so the commands above use `--kid 2`. To rotate, create a new file with a new number — old data decrypts with its old key ID ([`docs/10. 암호화/06. 키 발급.md`](docs/10.%20암호화/06.%20키%20발급.md) §3-6).
- Keys, the DB and `uploads/` belong together. Move them together to another PC; when starting fresh, create them all anew.
- The server refuses to start if a file is missing (optional keys excepted), its permissions are open beyond the owner, or a key meant for another purpose is supplied ([`docs/10. 암호화/08. 키 사용.md`](docs/10.%20암호화/08.%20키%20사용.md) §1-8).
- `keys/` is never committed (`.gitignore`). The paths the server reads are `backoffice.keys.*` in `server/be/src/main/resources/application.properties`.

## 7. Build

```bash
(cd core && ./gradlew check)       # static checks · tests (takes a few minutes) — last line BUILD SUCCESSFUL
(cd server && bin/release.sh build)  # release build — last line [release] 띄우려면: bin/release.sh deploy
```

The first line is optional. The second bundles BE · FE · SBOM into `releases/<release>/`.

## 8. Deploy

```bash
cd server
bin/release.sh deploy
```

When the last line is `[release] 배포했습니다 — <release>`, BE and FE are running. On the first run there is no DB yet, so the backup is skipped and the server creates the DB.

## 9. Run

Run from the `server` folder.

### 9-1. First login — register the primary-owner

With an empty DB, the login screen shows a registration popup. The temporary code to enter is in the server log.

```bash
grep "최초 등록 임시번호" logs/server.log | tail -1
```

Open `http://127.0.0.1:3200/login` in a browser and enter the temporary code, ID, password, employee number and name.

![First registration](docs/images/readme-01-first-registration.webp)

### 9-2. Sample data (optional)

Prompts for the ID and password you just created. Customer personal data is fake.

```bash
node ../scripts/data/seed-sample.mjs --url http://127.0.0.1:3200 --only customer,board
```

### 9-3. Stop · restart

```bash
bin/fe-ctl.sh stop && bin/be-ctl.sh stop                         # stop
bin/be-ctl.sh start --no-tail && bin/fe-ctl.sh start --no-tail   # restart (last deployed release)
```
