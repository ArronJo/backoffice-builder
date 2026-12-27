package backoffice.cli

import backoffice.crypto.Algorithms
import backoffice.crypto.CryptoAlgorithm
import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import org.cyclonedx.Version
import org.cyclonedx.generators.BomGeneratorFactory
import org.cyclonedx.model.Bom
import org.cyclonedx.model.Component
import org.cyclonedx.model.component.crypto.AlgorithmProperties
import org.cyclonedx.model.component.crypto.CryptoProperties
import org.cyclonedx.model.component.crypto.enums.AssetType
import org.cyclonedx.model.component.crypto.enums.CryptoFunction
import org.cyclonedx.model.component.crypto.enums.Mode
import org.cyclonedx.model.component.crypto.enums.Primitive
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * SBOM 을 읽어 라이선스 검사 · 오픈소스 고지 목록을 만들고, 암호 알고리즘 목록으로 CBOM 을 만든다 (docs/15. 품질 검사.md §4).
 * SBOM 은 CycloneDX JSON — BE 는 CycloneDX Gradle 플러그인, FE 는 @cyclonedx/cyclonedx-npm 이 만든다.
 */
object Boms {
    private val json = JsonMapper.builder().build()

    /**
     * 사내 전용 표시 — 빌더가 만든 모듈의 라이선스 이름 (docs/15. 품질 검사.md §4-7).
     * 같은 값이 core/build.gradle.kts(POM) · core/libs/fe/package.json 에 있다 — 바꾸면 셋을 함께 고친다.
     */
    const val INTERNAL_LICENSE = "LicenseRef-Backoffice-Internal"

    data class License(
        val id: String?,
        val name: String?,
        val text: String?,
    ) {
        val label: String get() = id ?: name ?: "?"
    }

    data class Package(
        val group: String,
        val name: String,
        val version: String,
        val licenses: List<License>,
        /** 라이선스 표현식 (예: `EPL-2.0 OR LGPL-2.1-only`) */
        val expression: String?,
    )

    /** `BE=<bom.json>` · `FE=<fe.cdx.json>` 꼴의 인자를 읽는다 */
    fun read(args: List<String>): List<Package> =
        args.flatMap { a ->
            val (group, file) = a.split('=', limit = 2).let { if (it.size == 2) it[0] to it[1] else "" to it[0] }
            components(json.readTree(Path.of(file).toFile())).map { c -> toPackage(group, c) }
        }

    private fun components(bom: JsonNode): List<JsonNode> {
        val out = mutableListOf<JsonNode>()

        fun walk(list: JsonNode?) {
            list?.values()?.forEach { c ->
                out.add(c)
                walk(c["components"])
            }
        }
        walk(bom["components"])
        return out.filter { it["type"]?.asString() in setOf("library", "framework", null) }
    }

    private fun toPackage(
        group: String,
        c: JsonNode,
    ): Package {
        val name =
            listOfNotNull(c["group"]?.asString()?.takeIf(String::isNotEmpty), c["name"].asString()).joinToString(
                if (c["purl"]?.asString()?.startsWith("pkg:npm") ==
                    true
                ) {
                    "/"
                } else {
                    ":"
                },
            )
        val lic = c["licenses"]?.values().orEmpty()
        val licenses =
            lic.mapNotNull { it["license"] }.map { l ->
                License(l["id"]?.asString(), l["name"]?.asString(), licenseText(l["text"]))
            }
        val expression = lic.firstNotNullOfOrNull { it["expression"]?.asString() }
        return Package(group, name, c["version"]?.asString() ?: "", licenses, expression)
    }

    /** 라이선스 원문 — CycloneDX 는 `encoding: base64` 로 담을 수 있다. 사람이 읽는 글로 풀어 둔다 (오픈소스 고지 화면이 그대로 보여 준다) */
    private fun licenseText(t: JsonNode?): String? {
        val content = t?.get("content")?.asString() ?: return null
        return if (t["encoding"]?.asString() == "base64") {
            String(
                java.util.Base64
                    .getMimeDecoder()
                    .decode(content),
                Charsets.UTF_8,
            )
        } else {
            content
        }
    }

    /**
     * 회사가 쓰면 문제가 될 수 있는 라이선스인가 — 강한 카피레프트(GPL · AGPL)와 서비스 · 상업 이용을 묶는 것(SSPL · BUSL · Elastic ·
     * Commons Clause · 크리에이티브 커먼즈 비영리(NC)). SPDX id 와 풀어 쓴 이름을 모두 본다. LGPL 은 아니다 (docs/15. 품질 검사.md §4-8)
     */
    private fun copyleft(s: String): Boolean {
        val t = s.lowercase()
        if ("lgpl" in t || "lesser general public" in t || "library general public" in t) return false
        return Regex(
            """\bagpl|\bgpl|general public license|affero|\bsspl|server side public|\bbusl|business source|elastic license|commons clause|cc-by(-sa)?-nc|noncommercial""",
        ).containsMatchIn(t)
    }

    /** 약한 카피레프트인가 — 고친 라이브러리 · 파일만 공개 대상(LGPL · MPL · EPL · OFL · CDDL). docs/15. 품질 검사.md §4-8-2 */
    private fun weakCopyleft(s: String): Boolean {
        val t = s.lowercase()
        return listOf(
            """lgpl|lesser general public|library general public""",
            """\bmpl\b|mpl-|mozilla public|\bepl\b|epl-|eclipse public""",
            """\bofl\b|ofl-|open font|\bcddl\b|cddl-|common development and distribution""",
        ).any { Regex(it).containsMatchIn(t) }
    }

    /** 이 패키지의 판정을 만든 라이선스의 이름 — 위반 · 주의면 문제가 되는 것, 조건부면 약한 카피레프트. 화면이 이것만 칠한다 */
    fun flagged(p: Package): List<String> {
        val names = p.expression?.split(Regex("\\s+(?:OR|AND|WITH)\\s+", RegexOption.IGNORE_CASE))?.map { it.trim('(', ')', ' ') } ?: p.licenses.map { it.label }
        val bad = names.filter(::copyleft)
        return (if (bad.isEmpty() && verdict(p) == Verdict.WEAK_COPYLEFT) names.filter(::weakCopyleft) else bad).distinct()
    }

    /** 고를 수 있는 라이선스 — 표현식은 괄호까지 풀어 선택지로 가르고, 목록은 각각을 하나의 선택지로 본다 */
    private fun choices(p: Package): List<String> =
        p.expression?.let { Expression(it).choices() }
            ?: p.licenses.map { listOfNotNull(it.id, it.name).joinToString(" ") }

    /**
     * SPDX 표현식을 선택지로 푼다 — 선택지마다 함께 지켜야 하는 라이선스를 ` AND ` 로 잇는다. AND 가 OR 보다 먼저 묶인다 (SPDX 부속서).
     * 괄호를 보지 않고 OR 로만 가르면 `(MIT OR Apache-2.0) AND GPL-3.0-only` 가 `(MIT` 를 고를 수 있는 것으로 보여 통과한다.
     * 괄호가 맞지 않거나 선택지가 [MAX_CHOICES] 를 넘으면 모두 지켜야 하는 것 하나로 본다
     */
    private class Expression(
        private val text: String,
    ) {
        private val tokens = Regex("""[()]|[^\s()]+""").findAll(text).map { it.value }.toList()
        private var at = 0

        fun choices(): List<String> = or()?.takeIf { at == tokens.size } ?: listOf(text.replace(Regex("\\s+OR\\s+", RegexOption.IGNORE_CASE), " AND "))

        private fun next(word: String) = tokens.getOrNull(at).equals(word, ignoreCase = true)

        private fun or(): List<String>? {
            var all = and() ?: return null
            while (next("OR")) {
                at++
                all = all + (and() ?: return null)
            }
            return all.takeIf { it.size <= MAX_CHOICES }
        }

        private fun and(): List<String>? {
            var all = atom() ?: return null
            while (next("AND")) {
                at++
                val right = atom() ?: return null
                if (all.size * right.size > MAX_CHOICES) return null
                all = all.flatMap { a -> right.map { "$a AND $it" } }
            }
            return all
        }

        private fun atom(): List<String>? {
            if (next("(")) {
                at++
                return or()?.takeIf { next(")") }?.also { at++ }
            }
            val from = at
            while (at < tokens.size && listOf("(", ")", "AND", "OR").none(::next)) at++
            return if (at == from) null else listOf(tokens.subList(from, at).joinToString(" "))
        }
    }

    private const val MAX_CHOICES = 256

    private fun hasCopyleft(choice: String) = choice.split(Regex("\\s+(AND|WITH)\\s+", RegexOption.IGNORE_CASE)).any(::copyleft)

    /** 고를 수 있는 라이선스(OR) 중 GPL · AGPL 이 아닌 것이 하나라도 있으면 통과. LGPL 은 수정하지 않는 조건으로 쓴다 (15 §6-14) */
    fun forbidden(p: Package): Boolean {
        val c = choices(p)
        return c.isNotEmpty() && c.all(::hasCopyleft)
    }

    /** 패키지 하나의 판정 — 보고서가 색으로 보여 준다 (docs/15. 품질 검사.md §4-8) */
    enum class Verdict(
        val label: String,
        /** 왜 이 판정인가 · 무엇을 확인하나 — 자체 판정이며 법률 검토가 아니다 */
        val reason: String,
    ) {
        FORBIDDEN(
            "위반 — GPL · AGPL 등 회사 사용에 제약",
            "GPL · AGPL(소스 공개 의무) 또는 SSPL · BUSL · 비영리(NC) 같은 서비스 · 상업 이용 제한 라이선스 중에서만 고를 수 있다. 쓰지 않는다 (사내 기준). 빼거나 다른 패키지로 바꾼다",
        ),
        COPYLEFT_CHOICE(
            "주의 — GPL 이 있으나 다른 라이선스를 고를 수 있다",
            "라이선스가 둘 이상 적혀 있고 그중 GPL 이 있다. 둘 중 하나를 골라 쓰는(OR) 이중 라이선스로 보고, GPL 이 아닌 쪽으로 쓴다고 판정해 통과시켰다. " +
                "SBOM 에는 '둘 중 하나(OR)' 인지 '둘 다(AND)' 인지가 없을 수 있다 — 패키지 원문(jar 의 META-INF/NOTICE.md · LICENSE 의 SPDX-License-Identifier 줄)에 OR 이 있는지 확인한다",
        ),
        UNKNOWN(
            "주의 — 라이선스 확인 필요",
            "SBOM 에 라이선스가 없다. 패키지 저장소 · 원문에서 라이선스를 직접 확인한다",
        ),
        WEAK_COPYLEFT(
            "조건부 — 약한 카피레프트(LGPL · MPL · EPL · OFL 등), 수정하지 않고 쓴다",
            "약한 카피레프트는 그 라이브러리 · 파일을 고쳐서 배포할 때만 고친 부분을 공개해야 하고, 고치지 않고 쓰는 우리 코드에는 조건이 번지지 않는다고 보고 허용한다 (사내 기준). 라이브러리를 고치지 않는다",
        ),
        INTERNAL("사내 전용", "빌더가 만든 모듈 — 오픈소스가 아니다 (15 §4-7)"),
        OK("통과", ""),
    }

    /** GPL · AGPL 이 아닌 쪽 — 이중 라이선스에서 우리가 고르는 라이선스 */
    fun alternatives(p: Package): List<String> = choices(p).filterNot(::hasCopyleft)

    fun verdict(p: Package): Verdict =
        when {
            internal(p) -> Verdict.INTERNAL

            unknown(p) -> Verdict.UNKNOWN

            forbidden(p) -> Verdict.FORBIDDEN

            choices(p).any(::hasCopyleft) -> Verdict.COPYLEFT_CHOICE

            // 약한 카피레프트 밖에 고를 수 없을 때만 조건부 — jakarta.persistence 처럼 BSD 도 고를 수 있으면 통과
            choices(p).all(::weakCopyleft) -> Verdict.WEAK_COPYLEFT

            else -> Verdict.OK
        }

    /** 판정 결과를 JSON 으로 — `cli licenses --report=<파일>` */
    fun verdictJson(packages: List<Package>): String =
        json.writerWithDefaultPrettyPrinter().writeValueAsString(
            packages.map { p ->
                val v = verdict(p)
                linkedMapOf(
                    "group" to p.group,
                    "name" to p.name,
                    "version" to p.version,
                    "license" to (p.expression ?: p.licenses.joinToString(" · ") { l -> l.label }.ifEmpty { "확인 필요" }),
                    "verdict" to v.name,
                    "label" to v.label,
                    "reason" to v.reason,
                    "choose" to if (v == Verdict.COPYLEFT_CHOICE) alternatives(p).joinToString(" 또는 ") else "",
                )
            },
        ) + "\n"

    fun unknown(p: Package) = p.expression == null && p.licenses.isEmpty()

    /** 사내 전용 모듈 — 오픈소스가 아니므로 라이선스 검사 · 오픈소스 고지에서 뺀다 */
    fun internal(p: Package) = p.expression == INTERNAL_LICENSE || p.licenses.any { it.label == INTERNAL_LICENSE }

    /**
     * 라이선스가 없는 [group] 의 구성요소에 사내 전용 표시를 붙인다 — 빌더 저장소에서 모듈끼리 잇는 프로젝트 의존성은
     * POM 을 거치지 않아 Gradle 플러그인이 라이선스를 적지 못한다. 고친 뒤 CycloneDX 스키마로 검사하고 쓴다. 붙인 개수를 돌려준다
     */
    fun markInternal(
        bomFile: Path,
        group: String,
    ): Int {
        val bom = json.readTree(bomFile.toFile()) as tools.jackson.databind.node.ObjectNode
        var n = 0

        fun walk(list: JsonNode?) {
            list?.values()?.forEach { c ->
                if (c["group"]?.asString() == group && (c["licenses"]?.isEmpty ?: true)) {
                    val lic = json.createObjectNode().apply { putObject("license").put("name", INTERNAL_LICENSE) }
                    (c as tools.jackson.databind.node.ObjectNode).putArray("licenses").add(lic)
                    n++
                }
                walk(c["components"])
            }
        }
        walk(bom["components"])
        val text = json.writerWithDefaultPrettyPrinter().writeValueAsString(bom)
        val schema = schemaFor(bom["specVersion"].asString())
        val errors = schema.validate(text, InputFormat.JSON)
        check(errors.isEmpty()) { "SBOM 스키마 오류 — 쓰지 않았다: " + errors.take(5).joinToString { "${it.instanceLocation} ${it.message}" } }
        Files.writeString(bomFile, text)
        return n
    }

    /** 오픈소스 고지 목록 (15 §4-5) — 이름 · 버전 · 라이선스 · 라이선스 원문 */
    fun ossJson(packages: List<Package>): String {
        val list =
            packages
                .distinctBy { Triple(it.group, it.name, it.version) }
                .sortedWith(compareBy({ it.group }, { it.name.lowercase() }))
                .map { p ->
                    linkedMapOf(
                        "group" to p.group,
                        "name" to p.name,
                        "version" to p.version,
                        "license" to (p.expression ?: p.licenses.joinToString(" · ") { l -> l.label }.ifEmpty { "확인 필요" }),
                        "texts" to p.licenses.mapNotNull { it.text },
                        // 판정 — 화면이 위반은 빨강 · 주의는 주황으로 칠한다 (docs/16. 화면.md §1-9)
                        "verdict" to verdict(p).name,
                        // 문제가 되는 라이선스 이름 — 이중 라이선스에서 GPL 쪽만 칠하고 다른 쪽(EPL 등)은 칠하지 않게
                        "flagged" to flagged(p),
                    )
                }
        return json.writerWithDefaultPrettyPrinter().writeValueAsString(list) + "\n"
    }

    /** CBOM — 원천은 공통 라이브러리의 알고리즘 목록 한 곳 (15 §4-3). CycloneDX 1.6 스키마로 검사한다 */
    fun cbom(out: Path): Int {
        val bom =
            Bom().apply {
                serialNumber = "urn:uuid:${UUID.randomUUID()}"
                Algorithms.all.forEach { addComponent(component(it)) }
            }
        val text = BomGeneratorFactory.createJson(Version.VERSION_16, bom).toJsonString()
        writeValidated(text, out)
        return Algorithms.all.size
    }

    /** 스키마 검사를 통과한 것만 쓴다 — 실패하면 이전 파일도 지워 틀린 CBOM 이 그 경로에 남지 않게 한다 */
    internal fun writeValidated(
        text: String,
        out: Path,
    ) {
        val errors = schemaFor("1.6").validate(text, InputFormat.JSON)
        if (errors.isNotEmpty()) {
            Files.deleteIfExists(out)
            error("CBOM 스키마 오류 — 파일을 쓰지 않았다: " + errors.joinToString { "${it.instanceLocation} ${it.message}" })
        }
        out.toAbsolutePath().parent?.let(Files::createDirectories)
        Files.writeString(out, text)
    }

    /**
     * CycloneDX 1.6 JSON 스키마 — cyclonedx-core-java jar 안의 스키마 파일을 읽는다. URL 로 받아 오지 않는다 (망분리).
     * 검사기는 정의 파일과 같은 json-schema-validator 이다 (버전은 gradle/libs.versions.toml) (cyclonedx-core-java 의 검사 기능은 옛 판 검사기를 부른다).
     */
    private val schemaRegistry by lazy {
        SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_7) { b ->
                b.schemaLoader { l ->
                    l.fetchRemoteResources(false)
                    l.schemaIdResolvers { it.mapPrefix("http://cyclonedx.org/schema/", "classpath:") }
                }
            }
    }

    private fun schemaFor(specVersion: String) = schemaRegistry.getSchema(SchemaLocation.of("http://cyclonedx.org/schema/bom-$specVersion.schema.json"))

    private fun component(a: CryptoAlgorithm): Component {
        val ap =
            AlgorithmProperties().apply {
                primitive = byName(Primitive.entries, a.primitive) { it.getName() }
                algorithmFamily = a.family
                parameterSetIdentifier = a.parameterSet
                a.mode?.let { m -> mode = byName(Mode.entries, m) { it.getName() } }
                cryptoFunctions = a.functions.map { f -> byName(CryptoFunction.entries, f) { it.getName() } }
                nistQuantumSecurityLevel = a.nistQuantumLevel
            }
        return Component().apply {
            type = Component.Type.CRYPTOGRAPHIC_ASSET
            bomRef = "crypto/algorithm/${a.name}"
            name = a.algorithmName
            description = a.purpose
            cryptoProperties =
                CryptoProperties().apply {
                    assetType = AssetType.ALGORITHM
                    algorithmProperties = ap
                }
        }
    }

    private fun <E> byName(
        values: List<E>,
        name: String,
        getName: (E) -> String,
    ): E = values.firstOrNull { getName(it) == name } ?: throw IllegalArgumentException("CycloneDX 에 없는 값: $name")
}
