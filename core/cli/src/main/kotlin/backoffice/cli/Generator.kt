package backoffice.cli

import freemarker.template.Configuration
import freemarker.template.TemplateExceptionHandler
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * 정의 파일로 BE · FE 코드를 만든다 (docs/14. 빌더 구조.md §1-3 · §3).
 * - 생성 파일(GENERATED) — 매번 덮어쓴다. 사람은 고치지 않는다. 맨 위에 "생성된 파일 — 고치지 말 것" (§3-3)
 * - 확장 파일 · 처음 파일(ONCE) — 없을 때 한 번만 만들고 그 뒤로 손대지 않는다 (§3-1)
 * 생성 틀은 jar 안의 우리 파일(`templates/`)만 쓴다 — 바깥에서 받은 틀을 돌리지 않는다 (§5-3-7-3).
 */
class Generator(
    private val defs: List<Definitions.Def>,
    private val root: Path,
    private val pkg: String,
) {
    enum class Mode { GENERATED, ONCE }

    data class Output(
        val path: String,
        val mode: Mode,
        val text: String,
    )

    private val fm =
        Configuration(Configuration.VERSION_2_3_34).apply {
            setClassLoaderForTemplateLoading(Generator::class.java.classLoader, "backoffice/templates")
            defaultEncoding = "UTF-8"
            templateExceptionHandler = TemplateExceptionHandler.RETHROW_HANDLER
            logTemplateExceptions = false
            wrapUncheckedExceptions = true
            fallbackOnNullLoopVariable = false
            numberFormat = "computer"
        }

    private val pkgPath = pkg.replace('.', '/')
    private val be = "be/src/main/kotlin/$pkgPath"

    /** 빌더 버전 — 업무 프로젝트가 고정해 쓸 공통 라이브러리 버전 (docs/14. 빌더 구조.md §5-2-4) */
    val builderVersion: String =
        Properties()
            .also { p -> Generator::class.java.getResourceAsStream("/backoffice/builder.properties")?.use(p::load) }
            .getProperty("version", "0.0.0")

    fun outputs(): List<Output> {
        val out = mutableListOf<Output>()
        val common = mapOf("pkg" to pkg, "defs" to defs, "builderVersion" to builderVersion)
        for (d in defs) {
            val m = common + mapOf("d" to d)
            out += kt("$be/generated/${d.entity}.kt", "be/Entity.kt.ftl", m)
            out += kt("$be/generated/${d.entity}Dtos.kt", "be/Dtos.kt.ftl", m)
            out += kt("$be/generated/${d.entity}ControllerBase.kt", "be/ControllerBase.kt.ftl", m)
            out += kt("$be/custom/${d.entity}Controller.kt", "be/Controller.kt.ftl", m, Mode.ONCE)
            out += Output(migrationPath(d), Mode.ONCE, render("be/migration.sql.ftl", m))
            out += Output("fe/src/generated/${d.menuId}/${d.entity}Screen.tsx", Mode.GENERATED, render("fe/Screen.tsx.ftl", m))
            out += Output("fe/src/custom/${d.menuId}/${d.entity}Page.tsx", Mode.ONCE, render("fe/Page.tsx.ftl", m))
            out += Output("fe/src/app/(app)/${d.menuId}/page.tsx", Mode.GENERATED, render("fe/route.tsx.ftl", m))
        }
        out += kt("$be/generated/Menus.kt", "be/Menus.kt.ftl", common)
        out += kt("be/src/test/kotlin/$pkgPath/generated/ArchitectureTest.kt", "be/ArchitectureTest.kt.ftl", common)
        out += kt("$be/Application.kt", "be/Application.kt.ftl", common, Mode.ONCE)
        out += Output("be/src/main/resources/application.properties", Mode.ONCE, render("be/application.properties.ftl", common))
        out += kt("be/build.gradle.kts", "be/build.gradle.kts.ftl", common, Mode.ONCE)
        out += kt("be/settings.gradle.kts", "be/settings.gradle.kts.ftl", common, Mode.ONCE)
        out += Output("be/gradle/libs.versions.toml", Mode.ONCE, render("be/libs.versions.toml.ftl", common))
        out += Output("be/config/detekt.yml", Mode.ONCE, resource("backoffice/config/detekt.yml"))
        out += Output(".editorconfig", Mode.GENERATED, render("root/editorconfig.ftl", common))
        out += Output(".gitignore", Mode.ONCE, render("root/gitignore.ftl", common))
        for (f in FE_GENERATED) out += Output("fe/$f", Mode.GENERATED, render("fe/${f.replace("(app)", "app-group")}.ftl", common))
        for (f in FE_ONCE) out += Output("fe/$f", Mode.ONCE, render("fe/${f.removePrefix(".")}.ftl", common))
        return out
    }

    /** 새 표는 한 번만 만든다 — 칸을 바꾸면 사람이 새 마이그레이션을 쓴다. 번호는 있는 것 다음 10 단위 */
    private fun migrationPath(d: Definitions.Def): String {
        val dir = root.resolve("be/src/main/resources/db/migration")
        val existing = if (Files.isDirectory(dir)) Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() } else emptyList()
        existing.firstOrNull { it.endsWith("__${d.table}.sql") }?.let { return "be/src/main/resources/db/migration/$it" }
        val used =
            existing.mapNotNull {
                Regex("^V1_(\\d{4})__.*")
                    .find(it)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
            }
        val before = defs.takeWhile { it !== d }.count { b -> existing.none { it.endsWith("__${b.table}.sql") } }
        val n = (used.maxOrNull() ?: 0) + MIGRATION_STEP * (before + 1)
        return "be/src/main/resources/db/migration/V1_%04d__%s.sql".format(n, d.table)
    }

    private fun kt(
        path: String,
        template: String,
        model: Map<String, Any>,
        mode: Mode = Mode.GENERATED,
    ) = Output(path, mode, KotlinFormat.format(path, render(template, model)))

    private fun render(
        template: String,
        model: Map<String, Any>,
    ): String {
        val w = StringWriter()
        fm.getTemplate(template).process(model, w)
        return w.toString()
    }

    private fun resource(path: String) =
        Generator::class.java.classLoader
            .getResourceAsStream(path)!!
            .use { String(it.readAllBytes()) }

    /** 쓰기 — 생성 파일은 덮어쓰고, 처음 파일은 없을 때만. @return 쓴 파일 수 */
    fun write(): Int {
        var n = 0
        for (o in outputs()) {
            val p = root.resolve(o.path)
            if (o.mode == Mode.ONCE && Files.exists(p)) continue
            if (Files.exists(p) && Files.readString(p) == o.text) continue
            Files.createDirectories(p.parent)
            Files.writeString(p, o.text)
            n++
        }
        return n
    }

    /** 다시 만들어 보고 저장소의 생성 파일과 다른 것을 찾는다 (§3-4). 생성 파일만 비교한다 */
    fun differences(): List<String> =
        outputs().filter { it.mode == Mode.GENERATED }.mapNotNull { o ->
            val p = root.resolve(o.path)
            when {
                !Files.exists(p) -> "${o.path} — 없다"
                Files.readString(p) != o.text -> "${o.path} — 다르다"
                else -> null
            }
        }

    companion object {
        private const val MIGRATION_STEP = 10
        val FE_GENERATED =
            listOf(
                "src/app/layout.tsx",
                "src/app/providers.tsx",
                // Tailwind CSS 4 — layout 이 불러오는 '@backoffice/fe/styles.css' 를 처리한다
                "postcss.config.mjs",
                // 기본 파비콘 — 설정한 파비콘이 없을 때 layout 이 /icon.svg 를 붙인다. app/icon.svg 에 두면 Next.js 가 늘 먼저 붙여 설정한 파비콘을 가린다 (docs/16. 화면.md §1-37)
                "public/icon.svg",
                // 웹 앱 매니페스트 — localhost · HTTPS 에서 앱으로 설치 (docs/16. 화면.md §1-27)
                "src/app/manifest.ts",
                // 화면 IP 확인 — Next proxy (docs/01. 접근 통제.md §1-8)
                "src/proxy.ts",
                "src/app/login/page.tsx",
                "src/app/oss/page.tsx",
                "src/app/(app)/layout.tsx",
                "src/app/(app)/page.tsx",
                "src/app/(app)/users/page.tsx",
                "src/app/(app)/audit/page.tsx",
                "src/app/(app)/pii-access/page.tsx",
                "src/app/(app)/approval/page.tsx",
                "src/app/(app)/devices/page.tsx",
                "src/app/(app)/ip-geo/page.tsx",
                "src/app/(app)/ip-allow/page.tsx",
                "src/app/(app)/ip-block/page.tsx",
                // 설정 > 업로드 파일 관리 — owner 이상 (docs/21. 파일 저장.md §11)
                "src/app/(app)/attachments/page.tsx",
                // 설정 > 시스템 설정 — primary-owner. /system-settings/<메뉴> 를 한 화면이 받는다 (docs/16. 화면.md §1-38-2)
                "src/app/(app)/system-settings/[[...menu]]/page.tsx",
                "src/app/(app)/password/page.tsx",
                // 도움말 — 설정의 "도움말" 이 여는 화면 (docs/16. 화면.md §1-24)
                "src/app/(app)/help/page.tsx",
                // 공지 · 차단 (docs/22. 공지사항.md)
                "src/app/(app)/bo-notice/page.tsx",
                "src/app/(app)/bo-notice/write/page.tsx",
                "src/app/(app)/bo-notice/view/page.tsx",
                "src/app/(app)/bo-block/page.tsx",
                "src/app/(app)/service-notice/page.tsx",
                "src/app/(app)/service-notice/write/page.tsx",
                "src/app/(app)/service-notice/view/page.tsx",
                "src/app/(app)/service-block/page.tsx",
                "src/app/(app)/service-block/write/page.tsx",
                "src/app/(app)/service-block/view/page.tsx",
                // 개인정보 유출 공지 — 목록 · 작성 · 보기 · 대상자 상세 (개인정보 보호법 제34조)
                "src/app/(app)/pii-breach/page.tsx",
                "src/app/(app)/pii-breach/write/page.tsx",
                "src/app/(app)/pii-breach/view/page.tsx",
                "src/app/(app)/pii-breach/subject/page.tsx",
                "src/app/maintenance/page.tsx",
            )
        val FE_ONCE =
            listOf(
                "package.json",
                "next.config.ts",
                "tsconfig.json",
                "eslint.config.mjs",
                ".prettierrc.json",
                "playwright.config.ts",
                "e2e/a11y.spec.ts",
                ".npmrc",
                ".gitignore",
            )
    }
}
