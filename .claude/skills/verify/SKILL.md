---
name: verify
description: backoffice-builder 의 BE 변경을 격리 서버에서 실제 요청으로 확인하는 법. 실제 서버(3200 · 8280)에는 공격 요청을 보내지 않는다.
---

# 격리 BE 로 확인하기

| 번호 | 할 일 | 방법 |
|---|---|---|
| 1 | 클래스패스 | 떠 있는 실제 BE 의 명령에서 빌린다 — `ps -o command= -p $(lsof -tiTCP:8280 -sTCP:LISTEN)` 의 `-cp` 값. Gradle `runServer` 는 쓰지 않는다 (CLAUDE.md §3-10) |
| 2 | 띄우기 | 작업 폴더 `server/`, `java ... -cp "$CP" com.snc.backoffice.ApplicationKt --server.port=18290` + 임시 폴더로 `--backoffice.db.path` · `geo.db` · `upload.dir` · `backup.dir` · `log.dir`. 여러 IP 를 흉내 내려면 `--backoffice.access.trusted-proxies=127.0.0.1` 과 `--backoffice.access.allow=127.0.0.1,::1,10.0.0.0/8,2001:db8::/32` 를 주고 `X-Forwarded-For` 로 보낸다. 키는 `../keys` 를 읽기만 한다 |
| 3 | 로그인 상태 | 비밀번호 봉투(ML-KEM)를 curl 로 만들기 어렵다 — 임시 DB 에 `bo_account` 한 줄(status `CHANGED`, `role_employee_no` = `employee_no`, `login_at` 지금)과 `bo_session` 한 줄(`id_hash` = 32바이트 난수의 SHA-384 — 2026-12-17 전: SHA-256)을 넣고, 난수의 base64url(패딩 없음)을 쿠키 `sid` 로 보낸다 |
| 4 | 기다리기 | 거절 묶음은 1분 창 + 15초 주기로 `bo_audit_outbox` → `bo_audit_chain` 로 간다. 몇 천 줄이면 1분 넘게 걸린다 — `bo_audit_outbox` 가 0 이 될 때까지 기다린 뒤 센다 |
| 5 | 정리 | 18290 프로세스가 `server.port=18290` 인지 확인하고 끈다. 임시 폴더를 지운다 |

- 느린 업로드 · 느린 내려받기는 python 소켓으로 흉내 낸다(본문 일부만 보내기 / `SO_RCVBUF` 4096 으로 받지 않기). 읽지 않는 내려받기는 Tomcat 이 약 60 ~ 70초 뒤 끊는다.
- `server/bin/*-ctl.sh` 의 오류 경로는 `bin/` 을 임시 폴더에 복사해(`fe/` · `logs/` 를 함께 만들어) 실행한다 — 실제 서버를 건드리지 않는다.
