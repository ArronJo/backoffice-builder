# 업무 서버 설정 — 빌더가 한 번만 만든다. 값의 뜻: 공통 라이브러리의 BackofficeProperties
# 키 파일 (docs/10. 암호화/08. 키 사용.md §1-8) — keys/ 는 Git · 배포물에 넣지 않는다 (§1-7)
backoffice.keys.aes.files=keys/personal-data-aes-256-kid1.key
backoffice.keys.aes.active-kid=1
# 감사 로그 체인 · 페퍼는 HMAC-SHA384 · 384비트 키 (CNSA 2.0)
# 감사 로그 키는 kid 로 가린다 — 바꿀 때 새 kid 파일을 더하고 hmac-active-kid 를 올린다 (docs/10. 암호화/03. 해시.md §3)
backoffice.keys.hmac=keys/audit-log-hmac-sha384-kid1.key
backoffice.keys.hmac-active-kid=1
# 키를 바꾸면 새 kid 의 첫 줄 hash 를 backoffice.keys.hmac-kid-from=<kid>:<hash> 로 적는다 (쉼표로 여럿) — 처음 설치는 kid 하나라 적지 않는다 (§3-5-1)
backoffice.keys.pepper=keys/password-pepper-hmac-sha384.key
backoffice.keys.pepper-active-kid=1
backoffice.keys.kem=keys/login-kem-1024.key
backoffice.keys.kem-public=keys/login-kem-1024.pub
# DB 백업 전용 키 · 백업 폴더 (docs/12. 백업.md §2)
backoffice.keys.backup=keys/db-backup-aes-256-kid1.key
backoffice.keys.upload=keys/upload-file-aes-256-kid1.key
backoffice.upload.dir=uploads
backoffice.backup.dir=backups
# IP 접속 허용 목록 — 비어 있으면 모두 거절 (docs/01. 접근 통제.md §1-4)
backoffice.access.allow=127.0.0.1,::1
# 신뢰 프록시 — 화면 서버(Next)만 적으면 X-Forwarded-For 가 위조된다. 앞단 사내 프록시가 실제 주소를 덧붙이는 구성에서만 적는다 (docs/01. 접근 통제.md §1-6-1)
backoffice.access.trusted-proxies=
# SQLite 파일 하나 (docs/13. 기술 스택.md §2-1)
backoffice.db.path=data/backoffice.db
# IP 위치 DB — 분기마다 새 판 (docs/06. 사용자 관리.md §4-8)
backoffice.geo.db=../data/ip-geo.db
# 도움말 화면의 SBOM · CBOM — owner 이상만 본다. 빌드가 만든 파일 (docs/19. 산출물 경로.md · docs/16. 화면.md §1-8 · §1-24)
backoffice.boms.be-sbom=be/build/reports/cyclonedx/bom.json
backoffice.boms.fe-sbom=fe/fe.cdx.json
backoffice.boms.cbom=be/build/reports/cbom/cbom.json
# 시스템명 · 로고 · 파비콘 — 비우면 backoffice · 기본 아이콘. 이름 40자 이하, 로고 png·jpg·webp·svg, 파비콘 ico·png·svg, 그림은 64KB 이하. 경로는 서버를 띄운 폴더 기준. 틀리면 기동을 막는다. 한글 이름은 \uXXXX 로 적는다 — .properties 는 ISO-8859-1 로 읽힌다 (docs/16. 화면.md §1-37)
#backoffice.branding.name=\uD68C\uC0AC \uBC31\uC624\uD53C\uC2A4
#backoffice.branding.logo=conf/logo.svg
#backoffice.branding.favicon=conf/favicon.ico
# 시스템명 글꼴 — 화면 서버 public/ 아래 글꼴 주소(woff2·woff·ttf·otf), 그 글꼴을 입힐 이름 안의 글자(비우면 이름 전체). 예시 글자: 회사
#backoffice.branding.name-font=/fonts/brand.woff2
#backoffice.branding.name-font-text=\uD68C\uC0AC
