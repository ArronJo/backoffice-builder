package backoffice.cli

import backoffice.pii.PiiType
import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import tools.jackson.databind.JsonNode
import tools.jackson.dataformat.yaml.YAMLMapper
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * 정의 파일(YAML) — 읽기 · 검사 (docs/14. 빌더 구조.md §2 · §6).
 * YAML 은 Jackson YAML(SnakeYAML Engine, YAML 1.2)로 읽고, 값의 타입은 JSON Schema 로 고정한다 (§2-7).
 * 스키마는 jar 안의 우리 파일만 읽는다 — `$ref` · `$schema` 를 URL 로 받아 오지 않는다 (§5-3-6).
 * 틀리면 만들지 않는다 (§2-2).
 */
object Definitions {
    /** 개인정보 칸에 maxLength 를 적지 않았을 때의 상한 */
    private const val PII_DEFAULT_MAX_LENGTH = 200

    /** recent 카드의 줄 수를 적지 않았을 때 */
    private const val DEFAULT_RECENT = 5

    class InvalidException(
        val problems: List<String>,
    ) : RuntimeException(problems.joinToString("\n"))

    data class Feature(
        val name: String,
        val minRole: String,
        val approval: Boolean,
    )

    data class Option(
        val value: String,
        val label: String,
    )

    data class Field(
        val name: String,
        val label: String,
        val type: String,
        val required: Boolean,
        val maxLength: Int,
        val pii: String?,
        val list: Boolean,
        val search: Boolean,
        val options: List<Option> = emptyList(),
        val multiple: Boolean = false,
        val defaultValue: String? = null,
    ) {
        val hasOptions: Boolean get() = options.isNotEmpty()

        /** 에디터 칸 — 문서 JSON 을 저장한다 (docs/14. 빌더 구조.md §6-13) */
        val rich: Boolean get() = type == "richtext"

        val column: String get() = snake(name)
        val upper: String get() = name.replaceFirstChar(Char::uppercase)
        val businessType: String get() = type.uppercase()
        val converter: String? get() = pii?.let { it.split('_').joinToString("") { p -> p.lowercase().replaceFirstChar(Char::uppercase) } }
        val sqlType: String
            get() =
                when {
                    pii != null -> "BLOB"
                    type == "boolean" -> "INTEGER"
                    else -> "TEXT"
                }
        val kotlinType: String get() = if (type == "boolean") "Boolean" else "String"
    }

    /** 카드 조건 하나 — 같은 값 비교. [bool] 이면 [value] 는 `true` · `false` */
    data class Cond(
        val field: String,
        val value: String,
        val bool: Boolean,
    )

    /** 대시보드 카드 (docs/14. 빌더 구조.md §6-14) — `count` · `recent` */
    data class Card(
        val type: String,
        val label: String,
        val size: Int,
        val where: List<Cond>,
    )

    data class Def(
        val file: String,
        val menuId: String,
        val menuName: String,
        val order: Int,
        val features: List<Feature>,
        val entity: String,
        val table: String,
        val numberPrefix: String,
        val fields: List<Field>,
        val scopeType: String,
        val scopeField: Field?,
        val attachments: Boolean,
        val cards: List<Card> = emptyList(),
    ) {
        /** 본인 · 부서 범위 — 대상 칸은 요청으로 받지 않고 세션 값으로 채운다 (docs/14. 빌더 구조.md §6-10) */
        val scoped: Boolean get() = scopeField != null
        val inputFields: List<Field> get() = fields.filter { it.name != scopeField?.name }
        val hasPii: Boolean get() = fields.any { it.pii != null }

        /** 본문(richtext) 칸이 있는 문서형 메뉴 — 목록에 본문 앞부분을 싣는다 (docs/16. 화면.md §1-35) */
        val hasRich: Boolean get() = fields.any { it.rich }
        val richField: String get() = fields.first { it.rich }.name
        val piiTypes: List<String> get() = fields.mapNotNull { it.pii }.distinct()
        val listFields: List<Field> get() = fields.filter { it.list }
        val searchFields: List<Field> get() = fields.filter { it.search }
        val featureNames: List<String> get() = features.map { it.name }

        fun has(feature: String) = features.any { it.name == feature }

        fun feature(name: String) = features.first { it.name == name }

        /** 화면 폴더 · 경로 이름 — `customer`, `order-item` */
        val screenName: String get() = entity.replaceFirstChar(Char::lowercase)
    }

    private val yaml = YAMLMapper.builder().build()
    private val featureOrder = listOf("list", "detail", "create", "update", "delete", "download")

    private val schema by lazy {
        val registry =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12) { b ->
                b.schemaLoader { it.fetchRemoteResources(false) }
            }
        val text = Definitions::class.java.getResourceAsStream("/backoffice/schema/definition.schema.json")!!.use { String(it.readAllBytes()) }
        registry.getSchema(text, InputFormat.JSON)
    }

    /** 폴더의 `*.yaml` · `*.yml` 을 모두 읽는다. [base] 는 생성 파일 머리 주석에 적을 상대 경로의 기준 */
    fun load(
        dir: Path,
        base: Path,
    ): List<Def> {
        val files =
            Files.list(dir).use { s -> s.filter { it.fileName.toString().matches(Regex(".*\\.ya?ml$")) }.sorted().toList() }
        if (files.isEmpty()) throw InvalidException(listOf("정의 파일이 없다: $dir"))
        val problems = mutableListOf<String>()
        val defs =
            files.mapNotNull { f ->
                val rel =
                    base
                        .toAbsolutePath()
                        .normalize()
                        .relativize(f.toAbsolutePath().normalize())
                        // 생성 파일 머리말에 들어간다 — OS 와 무관하게 '/' 로 적어야 Windows · macOS 생성 결과가 같다
                        .invariantSeparatorsPathString
                val node =
                    runCatching { yaml.readTree(f.toFile()) }.getOrElse {
                        problems += "$rel: YAML 을 읽을 수 없다"
                        return@mapNotNull null
                    }
                val errors = schema.validate(node)
                if (errors.isNotEmpty()) {
                    errors.forEach { problems += "$rel: ${it.instanceLocation} ${it.message}" }
                    return@mapNotNull null
                }
                toDef(rel, node, problems)
            }
        val dupMenus = defs.groupBy { it.menuId }.filter { it.value.size > 1 }.keys
        if (dupMenus.isNotEmpty()) problems += "메뉴 id 가 겹친다: $dupMenus"
        val dupTables = defs.groupBy { it.table }.filter { it.value.size > 1 }.keys
        if (dupTables.isNotEmpty()) problems += "표 이름이 겹친다: $dupTables"
        if (problems.isNotEmpty()) throw InvalidException(problems)
        return defs
    }

    private fun toDef(
        rel: String,
        n: JsonNode,
        problems: MutableList<String>,
    ): Def {
        val menu = n["menu"]
        val entity = n["entity"]
        val features =
            featureOrder.mapNotNull { name ->
                menu["features"][name]?.let { f ->
                    Feature(name, f["minRole"].asString().uppercase().replace('-', '_'), f["approval"]?.asBoolean() ?: false)
                }
            }
        val piiNames = PiiType.entries.map { it.name }.toSet()
        val fields = entity["fields"].values().map { toField(rel, it, piiNames, problems) }
        val dup = fields.groupBy { it.name }.filter { it.value.size > 1 }.keys
        if (dup.isNotEmpty()) problems += "$rel: 칸 이름이 겹친다: $dup"
        if (features.any { it.name in setOf("detail", "update", "delete") } && features.none { it.name == "list" }) {
            problems += "$rel: detail · update · delete 는 list 와 함께 연다 — 대상을 목록에서 고른다"
        }
        val scope = n["scope"]
        val scopeType = if (scope.isString) "ALL" else scope["type"].asString().uppercase()
        val scopeField = toScopeField(rel, scope, fields, problems)
        val attachments = n["attachments"]?.asBoolean() ?: false
        if (attachments && features.none { it.name == "detail" }) problems += "$rel: attachments 는 detail 과 함께 연다 — 첨부는 상세 화면에서 본다"
        if (attachments && features.none { it.name == "update" }) problems += "$rel: attachments 는 update 와 함께 연다 — 올리기 · 지우기 권한은 update 를 따른다"
        val cards = n["dashboard"]?.values()?.map { toCard(rel, it, fields, problems) }.orEmpty()
        if (cards.isNotEmpty() && features.none { it.name == "list" }) problems += "$rel: dashboard 는 list 와 함께 연다 — 카드는 목록과 같은 권한으로 보인다"
        return Def(
            rel,
            menu["id"].asString(),
            menu["name"].asString(),
            menu["order"].asInt(),
            features,
            entity["name"].asString(),
            entity["table"].asString(),
            entity["numberPrefix"].asString(),
            fields,
            scopeType,
            scopeField,
            attachments,
            cards,
        )
    }

    /** 카드 조건은 search 칸 · boolean 칸만, 개인정보 칸은 안 된다 — 목록 검색으로 이미 열어 둔 칸만 쓴다 (docs/14. 빌더 구조.md §6-14) */
    private fun toCard(
        rel: String,
        c: JsonNode,
        fields: List<Field>,
        problems: MutableList<String>,
    ): Card {
        val type = c["type"].asString()
        val label = c["label"].asString()
        val where =
            c["where"]
                ?.properties()
                ?.map { (name, v) ->
                    val f = fields.firstOrNull { it.name == name }
                    when {
                        f == null -> problems += "$rel: dashboard '$label' 의 where 칸 $name 이 entity.fields 에 없다"
                        f.pii != null -> problems += "$rel: dashboard '$label' — 개인정보 칸 $name 은 조건으로 쓸 수 없다"
                        !f.search && f.type != "boolean" -> problems += "$rel: dashboard '$label' — $name 은 search 칸이나 boolean 칸이 아니다"
                        (f.type == "boolean") != v.isBoolean -> problems += "$rel: dashboard '$label' — $name 의 값 타입이 칸과 다르다"
                        f.hasOptions && v.asString() !in f.options.map { it.value } -> problems += "$rel: dashboard '$label' — $name 의 값이 options 에 없다"
                    }
                    Cond(name, v.asString(), v.isBoolean)
                }.orEmpty()
        return Card(type, label, c["size"]?.asInt() ?: DEFAULT_RECENT, where)
    }

    private fun toField(
        rel: String,
        f: JsonNode,
        piiNames: Set<String>,
        problems: MutableList<String>,
    ): Field {
        val name = f["name"].asString()
        val pii = f["pii"]?.asString()
        if (pii != null && pii !in piiNames) problems += "$rel: $name 의 pii 종류 $pii 가 PiiType 에 없다 — 쓸 수 있는 값: ${piiNames.sorted()}"
        val search = f["search"]?.asBoolean() ?: false
        if (search && pii != null) problems += "$rel: $name — 개인정보 칸은 암호화되어 검색 조건이 될 수 없다"
        val options = f["options"]?.values()?.map { Option(it["value"].asString(), it["label"].asString()) }.orEmpty()
        val multiple = f["multiple"]?.asBoolean() ?: false
        val default = f["default"]?.asString()
        if (options.isNotEmpty() && f["type"].asString() != "string") problems += "$rel: $name — options 는 string 칸에만 쓴다"
        if (options.isNotEmpty() && pii != null) problems += "$rel: $name — 개인정보 칸에는 options 를 쓰지 않는다"
        val richMisuse = listOf(pii != null, search, options.isNotEmpty(), f["list"]?.asBoolean() == true).any { it }
        if (f["type"].asString() == "richtext" && richMisuse) {
            problems += "$rel: $name — richtext 칸은 개인정보 · 검색 · 목록 · options 로 쓸 수 없다"
        }
        if (multiple && options.isEmpty()) problems += "$rel: $name — multiple 은 options 와 함께 쓴다"
        if (default != null && default !in options.map { it.value }) problems += "$rel: $name — default 가 options 에 없다"
        if (options.map { it.value }.distinct().size != options.size) problems += "$rel: $name — options 의 값이 겹친다"
        return Field(
            name,
            f["label"].asString(),
            f["type"].asString(),
            f["required"]?.asBoolean() ?: false,
            // 개인정보 칸은 길이를 적지 않아도 상한을 둔다 — 암호화해 저장하는 칸에 아주 긴 값이 들어가지 않게
            f["maxLength"]?.asInt() ?: if (pii != null) PII_DEFAULT_MAX_LENGTH else 0,
            pii,
            f["list"]?.asBoolean() ?: false,
            search,
            options,
            multiple,
            default,
        )
    }

    private fun toScopeField(
        rel: String,
        scope: JsonNode,
        fields: List<Field>,
        problems: MutableList<String>,
    ): Field? {
        if (scope.isString) return null
        val name = scope["field"].asString()
        val f = fields.firstOrNull { it.name == name }
        when {
            f == null -> problems += "$rel: scope.field $name 이 entity.fields 에 없다"
            f.type != "string" -> problems += "$rel: scope.field $name 은 string 칸이어야 한다"
            f.pii != null -> problems += "$rel: scope.field $name — 개인정보 칸은 암호화되어 범위 비교에 쓸 수 없다"
        }
        return f
    }

    fun snake(camel: String): String = camel.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
}
