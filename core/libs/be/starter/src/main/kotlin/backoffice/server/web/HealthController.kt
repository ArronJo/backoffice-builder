package backoffice.server.web

import com.fasterxml.jackson.annotation.JsonInclude
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * 서버 상태 — 로그인 화면이 열릴 때 확인해 보여 준다 (docs/16. 화면.md §1-12).
 * 시스템명 · 로고 · 파비콘도 함께 싣는다 — 로그인 전에도 보여야 하고, 인증 예외 API 를 늘리지 않는다 (§1-37).
 *
 * - `UP`: 정상
 * - `DB_DOWN`: DB 에 `SELECT 1` 이 되지 않는다
 * - `RESTART_NEEDED`: classpath 의 jar · 클래스 폴더가 기동 뒤 다시 써졌다(개발 중 빌드) — 떠 있는 서버가 옛 클래스를 찾다가
 *   `NoClassDefFoundError` 로 "처리 중 오류" 를 낸다
 */
@RestController
class HealthController(
    private val jdbc: JdbcClient,
    private val blocks: backoffice.server.notice.Blocks,
    private val branding: Branding,
    private val settings: backoffice.server.system.SystemSettings,
) {
    private val log = LoggerFactory.getLogger(HealthController::class.java)
    private val classPath: List<Path> =
        System
            .getProperty("java.class.path", "")
            .split(File.pathSeparator)
            .filter { it.isNotBlank() }
            .map { Path.of(it) }
            .filter { it.isDirectory() || it.isRegularFile() }
    private val baseline = latestChange()

    enum class Status { UP, DB_DOWN, RESTART_NEEDED }

    /** 로그인 전에 부르므로 상태만 돌려준다 — 기동 시각 같은 내부 정보는 싣지 않는다 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class Result(
        val status: Status,
        /** BO 차단 중이면 BO_BLOCKED(owner 이상만), 평소에는 싣지 않는다. 서버가 살아 있어도 로그인할 수 없는 상태를 나눈다 */
        val access: String? = null,
        val title: String? = null,
        val message: String? = null,
        val content: String? = null,
        /** 시스템명 · 로고 · 파비콘 — 설정했을 때만 싣는다 (docs/16. 화면.md §1-37). 화면 서버가 모든 화면의 탭 제목 · 파비콘에 쓴다 */
        val brand: Branding.Info? = null,
        /** 가입 요청을 받는다 — 시스템 설정에서 켰을 때만 true 를 싣는다. 로그인 화면이 버튼을 보일지 정한다 (docs/16. 화면.md §1-38) */
        val signup: Boolean? = null,
    )

    /** 마지막 판정과 그 시각 — 같은 판정을 [CACHE_MILLIS] 동안 다시 쓴다. classpath 를 요청마다 훑지 않게 */
    @Volatile private var cached: Pair<Long, Status>? = null

    @BackofficeApi(public = true)
    @PostMapping("/api/health")
    fun health(): Result {
        val now = System.currentTimeMillis()
        cached?.let { (at, status) -> if (now - at < CACHE_MILLIS) return result(status) }
        val status =
            when {
                !dbAlive() -> Status.DB_DOWN
                latestChange() > baseline -> Status.RESTART_NEEDED
                else -> Status.UP
            }
        cached = now to status
        if (status != Status.UP) log.warn("서버 상태 — {}", status)
        return result(status)
    }

    private fun result(status: Status): Result {
        val signup = if (settings.on(backoffice.server.system.SystemSettings.Switch.SIGNUP)) true else null
        val b = blocks.bo() ?: return Result(status, brand = branding.info, signup = signup)
        return Result(status, "BO_BLOCKED", b.title, b.message, b.content, branding.info, signup)
    }

    private fun dbAlive(): Boolean =
        runCatching { jdbc.sql("SELECT 1").query(Int::class.java).single() == 1 }
            .onFailure { log.warn("DB 확인 실패 — {}", it.javaClass.simpleName) }
            .getOrDefault(false)

    /** classpath 에서 가장 늦게 바뀐 jar · 클래스 파일의 시각(밀리초). 없어진 것은 건너뛴다 */
    private fun latestChange(): Long =
        classPath.maxOfOrNull { entry ->
            if (!entry.isDirectory()) return@maxOfOrNull runCatching { Files.getLastModifiedTime(entry).toMillis() }.getOrDefault(0L)
            Files.walk(entry).use { s ->
                s
                    .filter { it.isRegularFile() }
                    .mapToLong { Files.getLastModifiedTime(it).toMillis() }
                    .max()
                    .orElse(0L)
            }
        } ?: 0L

    companion object {
        /** 판정을 다시 쓰는 시간 — 다시 확인 버튼을 바로 다시 눌러도 이만큼은 같은 값이다 */
        private const val CACHE_MILLIS = 5_000L
    }
}
