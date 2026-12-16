package backoffice.server.web

import backoffice.server.config.BackofficeProperties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** 시스템명 · 로고 · 파비콘 설정 검사 (docs/16. 화면.md §1-37) — 틀리면 기동을 막는다 */
class BrandingTest {
    @TempDir lateinit var dir: Path

    private fun branding(
        name: String = "",
        logo: String = "",
        favicon: String = "",
        font: String = "",
        fontText: String = "",
    ) = Branding(BackofficeProperties(branding = BackofficeProperties.Branding(name, logo, favicon, font, fontText)))

    private fun file(
        name: String,
        bytes: ByteArray,
    ) = dir.resolve(name).also { Files.write(it, bytes) }.toString()

    private val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"/>".toByteArray()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ico = byteArrayOf(0, 0, 1, 0, 1, 0)

    @Test
    fun `설정이 없으면 health 에 싣지 않는다`() {
        assertNull(branding().info)
    }

    @Test
    fun `이름은 공백을 하나로 줄이고, 그림은 data URI 로 바꾼다`() {
        val info = branding("  우리   백오피스 ", file("logo.svg", svg), file("favicon.ico", ico)).info!!
        assertEquals("우리 백오피스", info.name)
        assertTrue(info.logo!!.startsWith("data:image/svg+xml;base64,"))
        assertTrue(info.favicon!!.startsWith("data:image/x-icon;base64,"))
    }

    @Test
    fun `이름 글꼴은 같은 서버 주소와 이름 안의 글자만 받는다`() {
        val info = branding("예시생명 백오피스", font = "/fonts/BrandB.ttf", fontText = "예시생명").info!!
        assertEquals("/fonts/BrandB.ttf", info.nameFont)
        assertEquals("예시생명", info.nameFontText)
        assertNull(branding("우리 백오피스", font = "/fonts/a.woff2").info!!.nameFontText)
    }

    @Test
    fun `규칙을 어기면 대안과 함께 기동을 막는다`() {
        val bad =
            listOf(
                { branding(name = "가".repeat(Branding.NAME_MAX + 1)) },
                { branding(logo = dir.resolve("none.png").toString()) },
                { branding(logo = file("logo.gif", png)) },
                { branding(favicon = file("favicon.jpg", png)) },
                { branding(logo = file("fake.png", svg)) },
                { branding(favicon = file("fake.ico", png)) },
                { branding(logo = file("big.svg", svg + ByteArray(Branding.MAX_BYTES))) },
                { branding(name = "가", font = "https://cdn.example.com/a.woff2") },
                { branding(name = "가", font = "/fonts/../a.ttf") },
                { branding(name = "가", font = "/fonts/a'.ttf") },
                { branding(name = "가", font = "/fonts/a.css") },
                { branding(name = "가", fontText = "가") },
                { branding(name = "가", font = "/fonts/a.ttf", fontText = "나") },
            )
        for (b in bad) {
            val e = assertThrows<IllegalStateException> { b() }
            assertTrue(e.message!!.contains("대안:"), e.message)
        }
    }
}
