package backoffice.server.dashboard

import backoffice.crypto.Algorithms
import backoffice.crypto.password.PasswordHasher
import backoffice.server.auth.MinRole
import backoffice.server.auth.RoleGuide
import backoffice.server.config.BackofficeProperties
import backoffice.server.web.BackofficeApi
import backoffice.server.web.RequestContext
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.SpringBootVersion
import org.springframework.boot.info.BuildProperties
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.sqlite.SQLiteJDBCLoader

/**
 * 도움말 화면의 기본 정보 (docs/16. 화면.md §1-24) — 제품 이름 · 버전 · 빌드 시각은 로그인한 누구나,
 * 구성 버전(실행 환경 · 화면 · 데이터 저장소 · 비밀번호 해시 · 암호 모듈)은 `owner` 이상만 받는다 (사용자 결정, 2026-11-19).
 * 라이브러리 버전은 공격에 쓸 수 있는 정보라 화면이 숨기는 것으로 끝내지 않고 응답에서 뺀다 (§1-8 과 같은 이유).
 *
 * 값은 모두 실행 중에 읽는다 — 적어 둔 숫자가 없다. 읽지 못하면 [UNKNOWN].
 * - 제품 · 버전 · 빌드 시각: 업무 서버 빌드가 쓴 `META-INF/build-info.properties` (Spring Boot [BuildProperties])
 * - 화면 버전: 화면 SBOM 파일(`backoffice.boms.fe-sbom`) — 설치된 패키지에서 빌드가 만든 목록이다
 */
@RestController
class HelpController(
    private val buildInfo: ObjectProvider<BuildProperties>,
    private val boms: BomsController,
    private val props: BackofficeProperties,
    private val jdbc: JdbcClient,
) {
    data class Row(
        val label: String,
        val value: String,
    )

    data class Roles(
        val entries: List<RoleGuide.Entry>,
        val note: String,
    )

    /** 읽지 못한 값은 null — 화면이 "확인 불가" 로 보여 준다. [components] · [roles] 는 owner 이상에게만 (아니면 null) */
    data class Info(
        val product: String?,
        val version: String?,
        val builtAt: String?,
        val components: List<Row>?,
        val roles: Roles?,
    )

    @BackofficeApi(minRole = [MinRole.ANY])
    @PostMapping("/api/help/info")
    fun info(req: HttpServletRequest): Info {
        val role = RequestContext.of(req).role
        val owner = role != null && MinRole.OWNER.allows(role)
        val build = buildInfo.ifAvailable
        return Info(
            build?.name,
            // "unspecified" 는 Gradle 이 버전을 정하지 않았을 때 쓰는 값이다 — 버전이 아니다
            build?.version?.substringBefore('+')?.takeIf { it.isNotBlank() && it != "unspecified" },
            build?.time?.toString(),
            if (owner) components() else null,
            if (owner) Roles(RoleGuide.all(), RoleGuide.COMMON_NOTE) else null,
        )
    }

    private fun components(): List<Row> {
        val fe = boms.sbomOf(props.boms.feSbom)

        /** 화면 SBOM 에서 패키지 하나의 버전 — `@backoffice/fe` 는 group `@backoffice` · name `fe`, 범위 없는 `next` 는 group 이 빈 값 */
        fun feVersion(
            group: String,
            name: String,
        ): String =
            fe.components
                .firstOrNull { it.group == group && it.name == name }
                ?.version
                ?.ifBlank { null } ?: UNKNOWN
        val feRow =
            if (fe.available) {
                "Next.js ${feVersion("", "next")} · React ${feVersion("", "react")} · Tailwind CSS ${feVersion("", "tailwindcss")}"
            } else {
                "$UNKNOWN (화면 SBOM 파일이 없습니다)"
            }
        val library = semver(HelpController::class.java.`package`.implementationVersion)
        val libraryFe = if (fe.available) feVersion("@backoffice", "fe") else UNKNOWN
        val java = "Java ${Runtime.version()} (${System.getProperty("java.vendor", UNKNOWN)})"
        return listOf(
            Row("공통 라이브러리", "서버 $library · 화면 $libraryFe"),
            Row("실행 환경", "$java · Kotlin ${KotlinVersion.CURRENT} · Spring Boot ${SpringBootVersion.getVersion()}"),
            Row("화면", feRow),
            Row("데이터 저장소", "SQLite ${sqliteVersion()} (드라이버 ${driverVersion()})"),
            Row("비밀번호 해시", PasswordHasher.implementation()),
            Row("암호 모듈", runCatching { Algorithms.providers().entries.joinToString(" · ") { (p, a) -> "$p (${a.joinToString(", ")})" } }.getOrDefault(UNKNOWN)),
        )
    }

    private fun sqliteVersion(): String =
        runCatching {
            jdbc
                .sql("SELECT sqlite_version()")
                .query(String::class.java)
                .single()
        }.getOrDefault(UNKNOWN)

    /** 드라이버에 바로 묻는다 — 트랜잭션 안에서 DB 연결을 하나 더 얻으면 연결이 다 찼을 때 서로 기다리며 멈춘다 */
    private fun driverVersion(): String = runCatching { "SQLite JDBC ${SQLiteJDBCLoader.getVersion()}" }.getOrDefault(UNKNOWN)

    companion object {
        const val UNKNOWN = "확인 불가"

        /** 화면에는 x.y.z 만 — `+` 뒤 빌드 메타데이터는 산출물에만 남긴다 (docs/14. 빌더 구조.md §5-4-5) */
        fun semver(v: String?): String = v?.substringBefore('+')?.ifBlank { null } ?: UNKNOWN
    }
}
