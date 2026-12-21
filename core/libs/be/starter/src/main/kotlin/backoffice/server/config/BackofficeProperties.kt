package backoffice.server.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 업무 서버 설정 — `application.properties` 의 `backoffice.*`. 값의 근거는 칸마다 적은 문서다.
 * 기본값이 문서의 처음 값이고, 업무 프로젝트가 바꿀 수 있는 것만 여기에 둔다.
 */
@ConfigurationProperties("backoffice")
data class BackofficeProperties(
    val keys: Keys = Keys(),
    val access: Access = Access(),
    val db: Db = Db(),
    val backup: Backup = Backup(),
    val geo: Geo = Geo(),
    val log: Log = Log(),
    val rate: Rate = Rate(),
    val login: Login = Login(),
    val audit: Audit = Audit(),
    val boms: Boms = Boms(),
    val upload: Upload = Upload(),
    val session: Session = Session(),
    val branding: Branding = Branding(),
) {
    /**
     * 시스템명 · 로고 · 파비콘 (docs/16. 화면.md §1-37). 비우면 기본값(`backoffice` · 기본 아이콘) 그대로.
     * 그림 경로는 서버를 띄운 폴더 기준. 값이 규칙을 어기면 기동을 막는다 — 검사는 [backoffice.server.web.Branding]
     * [nameFont] 는 화면 서버 `public/` 아래 글꼴 주소(예: `/fonts/BrandB.ttf`), [nameFontText] 는 그 글꼴을 입힐 시스템명 안의 글자(비우면 이름 전체)
     */
    data class Branding(
        val name: String = "",
        val logo: String = "",
        val favicon: String = "",
        val nameFont: String = "",
        val nameFontText: String = "",
    )

    /**
     * 세션 쿠키 (docs/03. 로그인.md §6-10 · §6-11-1). 기본은 `__Host-sid` + Secure — HTTPS 에서만 쓰인다.
     * false 는 HTTPS 없이 이 PC(127.0.0.1)에서만 접속하는 구성 전용이다 — 쿠키 이름 `sid`, Secure 없음. 끄면 기동 로그에 크게 경고한다
     */
    data class Session(
        val secureCookie: Boolean = true,
    )

    /** 업로드 파일을 두는 곳 (docs/21. 파일 저장.md §1) */
    data class Upload(
        val dir: String = "uploads",
    )

    /** 키 파일 경로 (docs/10. 암호화/08. 키 사용.md §1-8) */
    data class Keys(
        val aes: Aes = Aes(),
        /** 감사 로그 체인 키 — HMAC-SHA384 · 384비트 (CNSA 2.0), 파일마다 kid 필수. 새 줄은 [hmacActiveKid] 로 계산한다 (docs/10. 암호화/03. 해시.md §3) */
        val hmac: List<String> = listOf("keys/audit-log-hmac-sha384-kid1.key"),
        val hmacActiveKid: Int = 1,
        /**
         * 감사 로그 키 교체 시점 — `<kid>:<그 kid 로 계산한 첫 줄 번호>` 를 쉼표로 (`backoffice.keys.hmac-kid-from=2:4715`).
         * 그 번호부터 kid 가 더 작은 줄은 어긋난 것으로 본다. DB 밖에 두어야 DB 를 고친 사람이 지우지 못한다 (docs/10. 암호화/03. 해시.md §3-10)
         */
        val hmacKidFrom: List<String> = emptyList(),
        /** 2026-12-17 전의 체인 줄을 확인할 옛 HMAC-SHA256 키 — 확인만. kid 가 없으면 kid 1. 그 전 줄이 없으면 비워 둔다 */
        val hmacLegacy: List<String> = emptyList(),
        /** 페퍼 — HMAC-SHA384 · 384비트. 새 해시는 [pepperActiveKid] 로 만든다 */
        val pepper: List<String> = listOf("keys/password-pepper-hmac-sha384.key"),
        val pepperActiveKid: Int = 1,
        /** 2026-12-17 전의 HMAC-SHA256 페퍼 — 확인만. 그 kid 의 계정이 모두 로그인 · 초기화되면 뺀다 */
        val pepperLegacy: List<String> = emptyList(),
        val kem: String = "keys/login-kem-1024.key",
        val kemPublic: String = "keys/login-kem-1024.pub",
        val backup: String = "keys/db-backup-aes-256-kid1.key",
        val upload: String = "keys/upload-file-aes-256-kid1.key",
        /** 바꾸기 전의 업로드 키 — 풀기 전용. 배치가 파일 키 · 이름을 [upload] 로 다시 감싼 뒤 뺀다 (docs/21. 파일 저장.md §3-7) */
        val uploadPrevious: List<String> = emptyList(),
        /** 서비스 서버 간 API 키 — 없으면 서비스 서버 서명 API 를 거절하고 기동은 한다 ([backoffice.server.service.ServiceAuth]) */
        val serviceApi: String = "keys/service-api-hmac-sha384.key",
    ) {
        data class Aes(
            val files: List<String> = listOf("keys/personal-data-aes-256-kid1.key"),
            val activeKid: Int = 1,
        )
    }

    /** IP 허용 목록 — 비어 있으면 모두 거절 (docs/01. 접근 통제.md §1-4) */
    data class Access(
        val allow: List<String> = emptyList(),
        val trustedProxies: List<String> = emptyList(),
        val block: Block = Block(),
    )

    /**
     * IP 자동 차단 기준 (docs/01. 접근 통제.md §2-3). 넘으면 그 IP 를 관리자가 풀 때까지 막는다.
     * 개수는 이 서버 메모리에서 센다 — 서버가 여럿이면 서버마다 따로 센다. 차단 목록은 DB 라 모든 서버가 함께 쓴다
     */
    data class Block(
        /** 자동 차단을 켠다. 끄면 수동 차단만 남는다 — 기동 로그에 크게 찍힌다 */
        val auto: Boolean = true,
        /** 같은 API 연타 — 같은 사람(로그인 전은 IP)이 같은 API 를 [burstMillis] 안에 [burstCount] 회 이상 */
        val burstCount: Int = 10,
        val burstMillis: Long = 1000,
        /** 로그인 대입 — 같은 IP 의 로그인 실패가 [loginMinutes] 분 안에 [loginFailures] 회 이상 (ID 합산) */
        val loginFailures: Int = 10,
        val loginMinutes: Long = 10,
        /** 화면이 만들지 않는 요청 — [abnormalMinutes] 분 안에 [abnormal] 회 이상 */
        val abnormal: Int = 5,
        val abnormalMinutes: Long = 10,
        /** 요청 횟수 제한 반복 — [rateLimitedWindowMinutes] 분 안에 서로 다른 [rateLimitedMinutes] 개의 1분 구간에서 429 */
        val rateLimitedMinutes: Int = 3,
        val rateLimitedWindowMinutes: Long = 10,
    )

    /** SQLite 파일 하나 (docs/13. 기술 스택.md §2-1) */
    data class Db(
        val path: String = "data/backoffice.db",
    )

    /** DB 백업 (docs/12. 백업.md §2) */
    data class Backup(
        val dir: String = "backups",
        val retentionDays: Int = 30,
    )

    /** IP 위치 DB (docs/06. 사용자 관리.md §4-7) */
    data class Geo(
        /** scripts/data/import-ip-geo.py 가 만드는 SQLite 파일. 업무 DB 와 따로다 */
        val db: String = "data/ip-geo.db",
    )

    /** 서버 로그 — 기본 5년, 1년 아래는 막는다 (docs/07. 개인정보 처리.md §2-9). logback-spring.xml 도 같은 키를 읽는다 */
    data class Log(
        val dir: String = "logs",
        val retentionDays: Int = 1826,
    )

    /** 요청 횟수 제한 (docs/02. API 규칙.md §4-3) */
    data class Rate(
        val beforeLoginPerMinute: Long = 60,
        val afterLoginPerMinute: Long = 600,
    )

    /** 1회용 번호 유효 시간 (docs/03. 로그인.md §5-8) · 임시 비밀번호 유효 시간 (docs/04. 비밀번호.md §5-7) */
    data class Login(
        val nonceSeconds: Int = 60,
        val tempPasswordHours: Int = 24,
    )

    /** 감사 로그 — 대기 표 밀림 경보 (docs/09. 감사 로그/01. 요구사항.md §4-22) */
    data class Audit(
        val delayAlertMinutes: Int = 5,
    )

    /**
     * 도움말 화면이 보여 주는 SBOM · CBOM 파일 (docs/16. 화면.md §1-8 · §1-24). 빌드가 만든 파일을 배포 때 함께 둔다 —
     * 경로는 docs/19. 산출물 경로.md. 기본값은 업무 저장소 최상위에서 서버를 띄울 때의 경로다
     */
    data class Boms(
        val beSbom: String = "be/build/reports/cyclonedx/bom.json",
        val feSbom: String = "fe/fe.cdx.json",
        val cbom: String = "be/build/reports/cbom/cbom.json",
    )
}
