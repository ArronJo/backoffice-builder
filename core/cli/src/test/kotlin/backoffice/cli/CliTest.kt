package backoffice.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class CliTest {
    @TempDir lateinit var dir: Path

    private fun def(yaml: String): Path {
        val d = Files.createDirectories(dir.resolve("definitions"))
        Files.writeString(d.resolve("a.yaml"), yaml.trimIndent())
        return d
    }

    private val good =
        """
        scope: all
        menu:
          id: order
          name: 주문
          order: 1
          features:
            list: { minRole: user }
            create: { minRole: owner }
        entity:
          name: Order
          table: orders
          numberPrefix: ORD
          fields:
            - { name: phone, label: 휴대폰, type: string, pii: PHONE, list: true }
            - { name: no, label: 메모, type: string }
        """

    @Test
    fun `생성 · 다시 생성 비교 — 생성 파일을 손으로 고치면 실패, 확장 파일은 그대로 둔다`() {
        val d = def(good)
        assertEquals(0, run(listOf("generate", d.toString(), dir.toString(), "com.acme.ops")))
        assertEquals(0, run(listOf("check", d.toString(), dir.toString(), "com.acme.ops")))
        val custom = dir.resolve("be/src/main/kotlin/com/acme/ops/custom/OrderController.kt")
        Files.writeString(custom, Files.readString(custom) + "// 사람이 고침\n")
        val gen = dir.resolve("be/src/main/kotlin/com/acme/ops/generated/OrderDtos.kt")
        Files.writeString(gen, Files.readString(gen) + "// 손으로 고침\n")
        assertEquals(1, run(listOf("check", d.toString(), dir.toString(), "com.acme.ops")))
        assertEquals(0, run(listOf("generate", d.toString(), dir.toString(), "com.acme.ops")))
        assertTrue(Files.readString(custom).endsWith("// 사람이 고침\n"))
        // YAML 1.2 — no 는 거짓이 아니라 글자다 (docs/14. 빌더 구조.md §2-7)
        assertTrue("val no: String?" in Files.readString(gen))
    }

    @Test
    fun `틀린 정의는 만들지 않는다 — 스키마 · PiiType · 개인정보 검색 조건`() {
        val bad =
            good
                .replace("minRole: user", "minRole: 결재자")
                .replace("pii: PHONE", "pii: PHONE_NO, search: true")
        val d = def(bad)
        val e = runCatching { Definitions.load(d, dir) }.exceptionOrNull() as Definitions.InvalidException
        assertTrue(e.problems.any { "minRole" in it }, e.problems.toString())
        assertEquals(1, run(listOf("generate", d.toString(), dir.toString(), "com.acme.ops")))
        assertTrue(Files.notExists(dir.resolve("be")))
        val d2 = def(good.replace("pii: PHONE", "pii: PHONE_NO, search: true"))
        val e2 = runCatching { Definitions.load(d2, dir) }.exceptionOrNull() as Definitions.InvalidException
        assertTrue(e2.problems.any { "PiiType 에 없다" in it } && e2.problems.any { "검색 조건" in it }, e2.problems.toString())
    }

    @Test
    fun `데이터 범위 — 없으면 만들지 않고, 범위 칸은 요청으로 받지 않는다`() {
        val noScope = def(good.replace("        scope: all\n", ""))
        val e = runCatching { Definitions.load(noScope, dir) }.exceptionOrNull() as Definitions.InvalidException
        assertTrue(e.problems.any { "scope" in it }, e.problems.toString())
        val piiScope = def(good.replace("scope: all", "scope: { type: owner, field: phone }"))
        val e2 = runCatching { Definitions.load(piiScope, dir) }.exceptionOrNull() as Definitions.InvalidException
        assertTrue(e2.problems.any { "범위 비교" in it }, e2.problems.toString())
        val d = def(good.replace("scope: all", "scope: { type: owner, field: no }"))
        assertEquals(0, run(listOf("generate", d.toString(), dir.toString(), "com.acme.ops")))
        val dtos = Files.readString(dir.resolve("be/src/main/kotlin/com/acme/ops/generated/OrderDtos.kt"))
        assertFalse("val no: String? = null" in dtos, dtos)
        val base = Files.readString(dir.resolve("be/src/main/kotlin/com/acme/ops/generated/OrderControllerBase.kt"))
        assertTrue("no = scope(req)" in base && "scopedSpec(s, req)" in base, base)
    }

    @Test
    fun `메뉴 목록 — 본인 · 부서 범위 메뉴는 표 · 칸 이름과 함께 범위를 싣고, all 은 싣지 않는다`() {
        val menus = dir.resolve("be/src/main/kotlin/com/acme/ops/generated/Menus.kt")
        assertEquals(0, run(listOf("generate", def(good).toString(), dir.toString(), "com.acme.ops")))
        assertFalse("Scope" in Files.readString(menus), Files.readString(menus))
        for (type in listOf("owner", "dept")) {
            val scoped = good.replace("scope: all", "scope: { type: $type, field: deptCode }").replace("name: no,", "name: deptCode,")
            assertEquals(0, run(listOf("generate", def(scoped).toString(), dir.toString(), "com.acme.ops")))
            val text = Files.readString(menus)
            assertTrue("scope = Menu.Scope(Business.Scope.${type.uppercase()}, \"orders\", \"dept_code\")," in text, text)
        }
    }

    @Test
    fun `대시보드 카드 — count · recent 두 종류, 조건은 search · boolean 칸만, 개인정보 칸 · SQL 은 안 된다`() {
        val withCards =
            good.replace(
                "            - { name: no, label: 메모, type: string }",
                "            - { name: no, label: 메모, type: string, search: true }\n            - { name: vip, label: VIP, type: boolean }",
            ) +
                "\n        dashboard:\n          - { type: count, label: VIP 주문, where: { vip: true, no: A1 } }\n          - { type: recent, label: 최근 주문, size: 3 }\n"
        val d = def(withCards)
        assertEquals(0, run(listOf("generate", d.toString(), dir.toString(), "com.acme.ops")))
        val base = Files.readString(dir.resolve("be/src/main/kotlin/com/acme/ops/generated/OrderControllerBase.kt"))
        assertTrue("@PostMapping(\"/api/order/dashboard\")" in base && "@BackofficeApi(minRole = [MinRole.USER])" in base, base)
        assertTrue("repo.count(base.and(same(\"vip\", true)).and(same(\"no\", \"A1\")))" in base, base)
        assertTrue("recent(base, 3)" in base && "@PiiScreen(\"order\")" in base, base)
        assertTrue("dashboard = true" in Files.readString(dir.resolve("be/src/main/kotlin/com/acme/ops/generated/Menus.kt")))

        val problems =
            listOf(
                withCards.replace("where: { vip: true, no: A1 }", "where: { phone: \"010\" }") to "개인정보 칸",
                withCards.replace("where: { vip: true, no: A1 }", "where: { vip: \"Y\" }") to "값 타입",
                withCards.replace("            - { name: no, label: 메모, type: string, search: true }", "            - { name: no, label: 메모, type: string }") to "search 칸",
                withCards.replace("list: { minRole: user }", "detail: { minRole: user }").replace("create: { minRole: owner }", "create: { minRole: owner }") to "list",
            )
        for ((yaml, expect) in problems) {
            val e = runCatching { Definitions.load(def(yaml), dir) }.exceptionOrNull() as? Definitions.InvalidException
            assertTrue(e != null && e.problems.any { expect in it }, "$expect — ${e?.problems}")
        }
        // 스키마 — 정해진 두 종류 밖의 카드 · SQL 같은 칸은 받지 않는다
        for (card in listOf("{ type: chart, label: 그래프 }", "{ type: count, label: 건수, sql: \"select 1\" }", "{ type: recent, label: 최근, size: 50 }")) {
            val e = runCatching { Definitions.load(def(withCards.replace("- { type: recent, label: 최근 주문, size: 3 }", "- $card")), dir) }.exceptionOrNull()
            assertTrue(e is Definitions.InvalidException, card)
        }
    }

    @Test
    fun `SVG — 허용 목록 밖은 멈추고 그림만 있는 파일은 통과한다`() {
        val d = Files.createDirectories(dir.resolve("svg"))
        val ns = "xmlns=\"http://www.w3.org/2000/svg\""
        val xlink = "xmlns:xlink=\"http://www.w3.org/1999/xlink\""
        Files.writeString(
            d.resolve("ok.svg"),
            "<!-- 주석 --><svg $ns $xlink><defs><linearGradient id=\"a\"><stop offset=\"0\"/></linearGradient></defs>" +
                "<rect fill=\"url(#a)\" width=\"1\" height=\"1\"/><use xlink:href=\"#a\"/></svg>",
        )
        assertEquals(0, run(listOf("svg", d.toString())))
        val bad =
            listOf(
                "<svg $ns><script>alert(1)</script></svg>",
                "<svg $ns onload=\"alert(1)\"/>",
                "<svg $ns><rect ONCLICK=\"alert(1)\"/></svg>",
                "<svg $ns><foreignObject/></svg>",
                "<svg $ns><style>*{}</style></svg>",
                "<svg $ns><image href=\"https://example.invalid/a.png\"/></svg>",
                "<svg $ns $xlink><use xlink:href=\"https://example.invalid/a.svg#b\"/></svg>",
                "<svg $ns $xlink><use href=\"java&#10;script:alert(1)\"/></svg>",
                "<svg $ns><rect fill=\"url(https://example.invalid/a)\"/></svg>",
                "<svg $ns><rect style=\"background:url(javascript:alert(1))\"/></svg>",
                "<svg $ns><animate attributeName=\"href\" to=\"javascript:alert(1)\"/></svg>",
                "<!DOCTYPE svg [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><svg $ns><text>&x;</text></svg>",
                "<html><svg $ns/></html>",
                "<svg $ns><rect",
            )
        for ((i, text) in bad.withIndex()) {
            val f = Files.writeString(d.resolve("bad$i.svg"), text)
            assertTrue(SvgCheck.check(f).isNotEmpty(), text)
            Files.delete(f)
        }
        Files.writeString(d.resolve("bad.SVG"), bad[0])
        assertEquals(1, run(listOf("svg", d.toString())))
        assertEquals(1, run(listOf("svg", dir.resolve("없는 폴더").toString())))
    }

    @Test
    fun `라이선스 — GPL 은 실패, LGPL · 이중 라이선스의 다른 쪽은 통과`() {
        val bom =
            """
            {"components":[
              {"type":"library","group":"a","name":"ok","version":"1","licenses":[{"license":{"id":"MIT"}}]},
              {"type":"library","group":"a","name":"dual","version":"1","licenses":[{"expression":"EPL-2.0 OR LGPL-2.1-only"}]},
              {"type":"library","group":"a","name":"lgpl","version":"1","licenses":[{"license":{"id":"LGPL-2.1-only"}}]}
            ]}
            """
        val f = dir.resolve("bom.json")
        Files.writeString(f, bom)
        assertEquals(0, run(listOf("licenses", "BE=$f")))
        Files.writeString(f, bom.replace("\"MIT\"", "\"GPL-3.0-only\""))
        assertEquals(1, run(listOf("licenses", "BE=$f")))
        assertEquals(0, run(listOf("oss", dir.resolve("oss.json").toString(), "BE=$f")))
        assertTrue("\"name\" : \"a:dual\"" in Files.readString(dir.resolve("oss.json")))
    }

    @Test
    fun `라이선스 판정 — 풀어 쓴 GPL 이름도 잡고, 패키지마다 판정을 쓴다`() {
        val f = dir.resolve("bom.json")
        Files.writeString(
            f,
            """
            {"components":[
              {"type":"library","group":"a","name":"full","version":"1","licenses":[{"license":{"name":"GNU General Public License v3"}}]},
              {"type":"library","group":"a","name":"agpl","version":"1","licenses":[{"license":{"id":"AGPL-3.0-only"}}]},
              {"type":"library","group":"a","name":"either","version":"1","licenses":[{"license":{"id":"EPL-2.0"}},{"license":{"id":"GPL-2.0-with-classpath-exception"}}]},
              {"type":"library","group":"a","name":"lesser","version":"1","licenses":[{"license":{"name":"GNU Lesser General Public License"}}]},
              {"type":"library","group":"a","name":"dual-lgpl","version":"1","licenses":[{"license":{"id":"EPL-2.0"}},{"license":{"id":"LGPL-2.1-only"}}]},
              {"type":"library","group":"a","name":"none","version":"1"},
              {"type":"library","group":"a","name":"sspl","version":"1","licenses":[{"license":{"id":"SSPL-1.0"}}]},
              {"type":"library","group":"a","name":"nc","version":"1","licenses":[{"license":{"id":"CC-BY-NC-4.0"}}]},
              {"type":"library","group":"a","name":"mit","version":"1","licenses":[{"license":{"id":"MIT"}}]}
            ]}
            """.trimIndent(),
        )
        val v = Boms.read(listOf("BE=$f")).associate { it.name to Boms.verdict(it) }
        assertEquals(Boms.Verdict.FORBIDDEN, v["a:full"])
        assertEquals(Boms.Verdict.FORBIDDEN, v["a:agpl"])
        assertEquals(Boms.Verdict.COPYLEFT_CHOICE, v["a:either"])
        assertEquals(Boms.Verdict.WEAK_COPYLEFT, v["a:lesser"])
        // EPL 도 LGPL 도 약한 카피레프트라 둘 중 하나를 골라도 조건부다
        assertEquals(Boms.Verdict.WEAK_COPYLEFT, v["a:dual-lgpl"])
        assertEquals(listOf("EPL-2.0"), Boms.alternatives(Boms.read(listOf("BE=$f")).first { it.name == "a:either" }))
        assertEquals(Boms.Verdict.UNKNOWN, v["a:none"])
        assertEquals(Boms.Verdict.OK, v["a:mit"])
        assertEquals(Boms.Verdict.FORBIDDEN, v["a:sspl"])
        assertEquals(Boms.Verdict.FORBIDDEN, v["a:nc"])
        val out = dir.resolve("verdicts.json")
        assertEquals(1, run(listOf("licenses", "--report=$out", "BE=$f")))
        assertTrue("\"verdict\" : \"FORBIDDEN\"" in Files.readString(out))
    }

    @Test
    fun `라이선스 판정 — 표현식의 괄호를 풀어, 함께 지켜야 하는 GPL 을 놓치지 않는다`() {
        fun verdict(e: String) = Boms.verdict(Boms.Package("BE", "a:x", "1", emptyList(), e))
        for (e in listOf(
            "(MIT OR Apache-2.0) AND GPL-3.0-only",
            "GPL-3.0-only AND (MIT OR Apache-2.0)",
            "MIT AND (GPL-2.0-only OR AGPL-3.0-only)",
            "(MIT OR (Apache-2.0 AND BSD-3-Clause)) and gpl-2.0-only",
            // 괄호가 맞지 않으면 모두 지켜야 하는 것으로 본다
            "(MIT OR GPL-3.0-only",
        )) {
            assertEquals(Boms.Verdict.FORBIDDEN, verdict(e), e)
        }
        assertEquals(Boms.Verdict.COPYLEFT_CHOICE, verdict("MIT OR GPL-3.0-only AND BSD-3-Clause"))
        assertEquals(Boms.Verdict.COPYLEFT_CHOICE, verdict("(EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0) AND MIT"))
        assertEquals(Boms.Verdict.OK, verdict("MIT AND ISC AND BSD-3-Clause"))
        assertEquals(Boms.Verdict.OK, verdict("(MIT OR Apache-2.0) AND Zlib"))
        assertEquals(Boms.Verdict.WEAK_COPYLEFT, verdict("EPL-2.0 OR LGPL-2.1-only"))
    }

    @Test
    fun `새 업무 저장소는 비밀값 · 첨부 폴더를 Git 에 넣지 않고, IP 위치 DB 를 저장소 안에서 읽는다`() {
        val templates = Generator::class.java.classLoader

        fun text(name: String) = templates.getResourceAsStream("backoffice/templates/$name")!!.use { String(it.readAllBytes()) }
        val ignored = text("root/gitignore.ftl").lines()
        for (dir in listOf("keys/", "data/", "backups/", "uploads/", "logs/")) assertTrue(dir in ignored, dir)
        assertTrue("backoffice.geo.db=data/ip-geo.db" in text("be/application.properties.ftl").lines())
    }

    @Test
    fun `오픈소스 고지 — base64 로 담긴 라이선스 원문을 글로 풀어 쓴다`() {
        val f = dir.resolve("bom.json")
        val text =
            java.util.Base64
                .getEncoder()
                .encodeToString("MIT License 원문".toByteArray())
        Files.writeString(
            f,
            """{"components":[{"type":"library","group":"a","name":"b","version":"1","licenses":[{"license":{"id":"MIT","text":{"content":"$text","encoding":"base64"}}}]}]}""",
        )
        val out = dir.resolve("oss.json")
        assertEquals(0, run(listOf("oss", out.toString(), "BE=$f")))
        assertTrue("MIT License 원문" in Files.readString(out))
    }

    @Test
    fun `사내 전용 — 표시를 붙이고 라이선스 검사 · 고지 목록에서 뺀다`() {
        val f = dir.resolve("bom.json")
        Files.writeString(
            f,
            """
            {"bomFormat":"CycloneDX","specVersion":"1.6","version":1,"components":[
              {"type":"library","group":"backoffice","name":"crypto","version":"1"},
              {"type":"library","group":"a","name":"ok","version":"1","licenses":[{"license":{"id":"MIT"}}]}
            ]}
            """.trimIndent(),
        )
        assertEquals(0, run(listOf("internal", f.toString(), "backoffice")))
        assertTrue(Boms.INTERNAL_LICENSE in Files.readString(f))
        assertTrue(Boms.read(listOf("BE=$f")).count(Boms::internal) == 1)
        val out = dir.resolve("oss.json")
        assertEquals(0, run(listOf("oss", out.toString(), "BE=$f")))
        val oss = Files.readString(out)
        assertTrue("a:ok" in oss && "backoffice:crypto" !in oss, oss)
        assertEquals(0, run(listOf("licenses", "BE=$f")))
    }

    @Test
    fun `CBOM — 알고리즘 목록으로 만들고 CycloneDX 1·6 스키마를 통과한다`() {
        val out = dir.resolve("cbom.json")
        assertEquals(0, run(listOf("cbom", out.toString())))
        val text = Files.readString(out)
        assertTrue("ML-KEM-1024" in text && "\"cryptographic-asset\"" in text)
        // NIST 양자내성 등급 — ML-KEM-1024 · AES-256-GCM 은 5, SHA-384 는 4 (CNSA 2.0, 2026-12-17)
        assertTrue("\"nistQuantumSecurityLevel\" : 5" in text && "\"nistQuantumSecurityLevel\" : 4" in text, text)
        assertTrue("HMAC-SHA384" in text && "SHA-384" in text, text)
    }

    @Test
    fun `CBOM — 스키마를 지나지 못하면 쓰지 않고 이전 파일도 지운다`() {
        val out = dir.resolve("cbom.json")
        Files.writeString(out, "{}")
        assertThrows<IllegalStateException> { Boms.writeValidated("""{"bomFormat":"CycloneDX","specVersion":"1.6","components":[{"type":"없는-종류"}]}""", out) }
        assertFalse(Files.exists(out))
    }
}
