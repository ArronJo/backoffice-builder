package backoffice.server.dashboard

import backoffice.server.auth.MinRole
import backoffice.server.config.BackofficeProperties
import backoffice.server.web.BackofficeApi
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/**
 * 도움말 화면의 SBOM · CBOM (docs/16. 화면.md §1-8 · §1-24) — `owner` 이상만 본다 (사용자 결정 2026-11-18). 화면 공개 폴더에 두지 않고 이 API 로만 준다
 * (라이브러리 버전 · 암호 알고리즘은 공격에 쓸 수 있는 정보라 로그인 확인 · 감사 로그를 거치게).
 * 파일은 빌드가 만든 CycloneDX JSON 이다 — 없으면 available = false 로 알린다.
 */
@RestController
class BomsController(
    private val props: BackofficeProperties,
) {
    data class Component(
        val group: String,
        val name: String,
        val version: String,
        val license: String,
        val purl: String,
    )

    data class Sbom(
        val available: Boolean,
        val spec: String?,
        val generatedAt: String?,
        val tool: String?,
        val components: List<Component>,
    )

    data class Algorithm(
        val name: String,
        val primitive: String,
        val parameterSet: String,
        val mode: String,
        val functions: List<String>,
        val purpose: String,
        /** NIST 양자내성 보안 등급 — 0 은 양자 컴퓨터에 깨진다는 뜻. 없으면 null (CycloneDX `nistQuantumSecurityLevel`) */
        val quantumLevel: Int?,
    )

    data class Cbom(
        val available: Boolean,
        val spec: String?,
        val algorithms: List<Algorithm>,
    )

    data class Sboms(
        val be: Sbom,
        val fe: Sbom,
    )

    private val json = JsonMapper.builder().build()

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/boms/sbom")
    fun sbom(): Sboms = Sboms(sbomOf(props.boms.beSbom), sbomOf(props.boms.feSbom))

    @Volatile
    private var cbomCache: Pair<java.nio.file.attribute.FileTime?, Cbom>? = null

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/boms/cbom")
    fun cbom(): Cbom {
        val stamp = runCatching { Files.getLastModifiedTime(Path.of(props.boms.cbom)) }.getOrNull()
        cbomCache?.takeIf { it.first == stamp }?.let { return it.second }
        return parseCbom().also { cbomCache = stamp to it }
    }

    private fun parseCbom(): Cbom {
        val bom = read(props.boms.cbom) ?: return Cbom(false, null, emptyList())
        val algorithms =
            bom["components"]?.values().orEmpty().map { c ->
                val a = c.path("cryptoProperties").path("algorithmProperties")
                Algorithm(
                    c.path("name").asString(""),
                    a.path("primitive").asString(""),
                    a.path("parameterSetIdentifier").asString(""),
                    a.path("mode").asString(""),
                    a.path("cryptoFunctions").values().map { it.asString("") },
                    c.path("description").asString(""),
                    a["nistQuantumSecurityLevel"]?.takeIf { it.isNumber }?.asInt(),
                )
            }
        return Cbom(true, bom.path("specVersion").asString(null), algorithms)
    }

    private fun read(path: String): JsonNode? {
        val p = Path.of(path)
        if (!Files.isRegularFile(p)) return null
        return runCatching { json.readTree(p.toFile()) }.getOrNull()
    }

    /**
     * 읽은 SBOM — 파일 경로와 수정 시각이 같으면 다시 읽지 않는다. 파일은 판(releases/)마다 고정이라 판이 바뀌기 전에는 변하지 않는다.
     * 요청마다 2MB JSON 을 읽어 풀면 그동안 쓰기 잠금(요청 트랜잭션)을 쥐어, 기동 직후처럼 느릴 때 다른 요청이 DB 잠금 대기(5초)를 넘겨 실패했다 (2026-12-16)
     */
    private val sboms = java.util.concurrent.ConcurrentHashMap<String, Pair<java.nio.file.attribute.FileTime?, Sbom>>()

    /** SBOM 파일 하나를 읽는다 — 도움말 화면의 구성 버전(화면 쪽)도 이것으로 읽는다 (HelpController) */
    fun sbomOf(path: String): Sbom {
        val stamp = runCatching { Files.getLastModifiedTime(Path.of(path)) }.getOrNull()
        sboms[path]?.takeIf { it.first == stamp }?.let { return it.second }
        return parseSbom(path).also { sboms[path] = stamp to it }
    }

    private fun parseSbom(path: String): Sbom {
        val bom = read(path) ?: return Sbom(false, null, null, null, emptyList())
        val out = mutableListOf<Component>()

        fun walk(list: JsonNode?) {
            list?.values()?.forEach { c ->
                if (c.path("type").asString("library") in setOf("library", "framework")) out.add(component(c))
                walk(c["components"])
            }
        }
        walk(bom["components"])
        val meta = bom.path("metadata")
        val tools =
            meta
                .path("tools")
                .path("components")
                .values()
                .joinToString(" · ") { "${it.path("name").asString("")} ${it.path("version").asString("")}".trim() }
        return Sbom(true, bom.path("specVersion").asString(null), meta.path("timestamp").asString(null), tools.ifEmpty { null }, out)
    }

    private fun component(c: JsonNode): Component {
        val license =
            c
                .path("licenses")
                .values()
                .mapNotNull { l -> l["expression"]?.asString() ?: l.path("license").let { it["id"]?.asString() ?: it["name"]?.asString() } }
                .joinToString(" · ")
        return Component(c.path("group").asString(""), c.path("name").asString(""), c.path("version").asString(""), license, c.path("purl").asString(""))
    }
}
