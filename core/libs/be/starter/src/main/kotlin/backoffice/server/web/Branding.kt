package backoffice.server.web

import backoffice.server.config.BackofficeProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * 시스템명 · 로고 · 파비콘 (docs/16. 화면.md §1-37) — `backoffice.branding.*` 를 기동할 때 한 번 읽어 검사한다.
 * 값이 규칙을 어기면 기동을 막는다 — 틀린 설정이 '기본 화면' 으로 조용히 넘어가지 않게.
 * 화면에는 로그인 전에도 보여야 해서 공개 API `/api/health` 응답에 싣는다 — 인증 예외 API 를 늘리지 않는다 (docs/22. 공지사항.md §5-5).
 * 그림은 data URI 로 내준다 — 화면의 CSP `img-src 'self' data:` 안이고, `<img>` · 파비콘으로 그린 SVG 는 스크립트가 돌지 않는다.
 */
@Component
class Branding(
    props: BackofficeProperties,
) {
    /** 화면에 주는 값 — 설정이 없는 칸은 null */
    data class Info(
        val name: String?,
        val logo: String?,
        val favicon: String?,
        /** 시스템명 글꼴 주소 — 화면 서버 public/ 아래. 화면의 CSP `font-src 'self'` 안이다 */
        val nameFont: String? = null,
        /** 그 글꼴을 입힐 글자 — 시스템명 안에 있다. null 이면 이름 전체 */
        val nameFontText: String? = null,
    )

    /** 하나도 설정하지 않았으면 null — health 응답에 싣지 않는다 */
    val info: Info? = load(props.branding)

    private fun load(c: BackofficeProperties.Branding): Info? {
        val name =
            c.name
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifEmpty { null }
        check(name == null || name.length <= NAME_MAX) { fail("backoffice.branding.name 은 ${NAME_MAX}자 이하여야 합니다 (지금 ${name!!.length}자).") }
        val logo = image("logo", c.logo, LOGO_TYPES)
        val favicon = image("favicon", c.favicon, FAVICON_TYPES)
        val font = c.nameFont.trim().ifEmpty { null }
        val fontText = c.nameFontText.trim().ifEmpty { null }
        check(font == null || FONT_URL.matches(font)) {
            fail("backoffice.branding.name-font 는 화면 서버 public/ 아래 글꼴 주소(/ 로 시작, ${FONT_TYPES.joinToString(" · ")})여야 합니다: $font")
        }
        check(fontText == null || font != null) { fail("backoffice.branding.name-font-text 는 name-font 와 함께 적어야 합니다.") }
        check(fontText == null || (name != null && name.contains(fontText))) {
            fail("backoffice.branding.name-font-text 가 시스템명 안에 없습니다: $fontText")
        }
        LoggerFactory.getLogger(Branding::class.java).info(
            "시스템명 · 로고 · 파비콘: 이름 {} · 로고 {} · 파비콘 {} · 이름 글꼴 {}",
            name ?: "기본값",
            c.logo.ifBlank { "기본값" },
            c.favicon.ifBlank { "기본값" },
            font?.let { "$it (${fontText ?: "이름 전체"})" } ?: "기본값",
        )
        return if (name == null && logo == null && favicon == null && font == null) null else Info(name, logo, favicon, font, fontText)
    }

    /** 그림 파일 → data URI. 확장자 · 크기 · 파일 머리(실제 그 형식인지)를 본다 */
    private fun image(
        key: String,
        raw: String,
        types: Map<String, Kind>,
    ): String? {
        val value = raw.trim().ifEmpty { return null }
        val path = Path.of(value)
        val ext =
            path.fileName
                .toString()
                .substringAfterLast('.', "")
                .lowercase()
        val kind = types[ext]
        check(kind != null) { fail("backoffice.branding.$key 는 ${types.keys.joinToString(" · ")} 파일이어야 합니다: $value") }
        check(Files.isRegularFile(path)) { fail("backoffice.branding.$key 파일이 없습니다: ${path.toAbsolutePath().normalize()}") }
        check(Files.size(path) <= MAX_BYTES) { fail("backoffice.branding.$key 파일이 ${MAX_BYTES / KB}KB 를 넘습니다: $value") }
        val bytes = Files.readAllBytes(path)
        check(kind.matches(bytes)) { fail("backoffice.branding.$key 파일의 내용이 .$ext 형식이 아닙니다: $value") }
        return "data:${kind.mime};base64," + Base64.getEncoder().encodeToString(bytes)
    }

    /** 그림 형식 — MIME 과 파일 머리 검사 */
    enum class Kind(
        val mime: String,
        val matches: (ByteArray) -> Boolean,
    ) {
        PNG("image/png", { it.startsWith(0x89, 0x50, 0x4E, 0x47) }),
        JPEG("image/jpeg", { it.startsWith(0xFF, 0xD8, 0xFF) }),
        WEBP("image/webp", { it.size >= WEBP_TAG + WEBP_TAG_LEN && it.startsWith(0x52, 0x49, 0x46, 0x46) && String(it, WEBP_TAG, WEBP_TAG_LEN, Charsets.US_ASCII) == "WEBP" }),
        ICO("image/x-icon", { it.startsWith(0x00, 0x00, 0x01, 0x00) }),
        SVG("image/svg+xml", { String(it, Charsets.UTF_8).contains("<svg") }),
    }

    companion object {
        /** 머리글 한 줄에 들어가는 길이 */
        const val NAME_MAX = 40
        private const val KB = 1024

        /** 그림 상한 — data URI 로 모든 화면의 HTML 에 들어가므로 작게 둔다 */
        const val MAX_BYTES = 64 * KB
        private const val WEBP_TAG = 8
        private const val WEBP_TAG_LEN = 4
        val LOGO_TYPES = mapOf("png" to Kind.PNG, "jpg" to Kind.JPEG, "jpeg" to Kind.JPEG, "webp" to Kind.WEBP, "svg" to Kind.SVG)
        val FAVICON_TYPES = mapOf("ico" to Kind.ICO, "png" to Kind.PNG, "svg" to Kind.SVG)
        val FONT_TYPES = listOf("woff2", "woff", "ttf", "otf")

        /** 같은 서버 경로만 — 외부 주소 · `..` · 따옴표 같은 CSS 를 깨는 글자를 받지 않는다 */
        private val FONT_URL = Regex("^/(?!.*\\.\\.)[A-Za-z0-9._/-]+\\.(${FONT_TYPES.joinToString("|")})$")

        private fun fail(msg: String) =
            "$msg — 대안: 업무 서버의 conf/branding.env(BACKOFFICE_BRANDING_*) 또는 application.properties(backoffice.branding.*) 값을 고치거나 지우고 다시 기동하세요 (docs/16. 화면.md §1-37)"

        private fun ByteArray.startsWith(vararg head: Int) = size >= head.size && head.indices.all { this[it] == head[it].toByte() }
    }
}
