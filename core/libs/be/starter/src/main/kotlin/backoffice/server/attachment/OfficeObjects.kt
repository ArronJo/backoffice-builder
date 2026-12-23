package backoffice.server.attachment

import backoffice.server.web.ApiException
import java.net.URI

/**
 * 오피스 문서에 넣은 개체 (docs/21. 파일 저장.md §4-6-7, 사용자 결정 2026-12-23) — 다른 오피스 문서와 그림 같은 아는 종류만 받는다.
 * 파일을 통째로 품는 개체(Package)와 바깥에 연결하는 개체는 실행 파일 · 저절로 접속하는 연결을 숨길 수 있어 거절한다
 */
internal object OfficeObjects {
    val MACROS = setOf("_VBA_PROJECT", "_VBA_PROJECT_CUR", "VBA", "MACROS")

    /** 받는 OLE 개체의 종류 — CLSID 를 파일에 적힌 순서로 */
    private val KNOWN =
        setOf(
            // 그림판 그림
            "0a00030000000000c000000000000046",
            // 클립 아트
            "2600030000000000c000000000000046",
            // Word 그림
            "0709020000000000c000000000000046",
            // think-cell 차트 배치 정보
            "5838ab3ee0a03b4aa405f4d525e85265",
        )
    private const val NO_CLASS = "00000000000000000000000000000000"

    /** 넣은 개체를 가리키는 관계인가 */
    fun isObject(type: String) = type.endsWith("/package") || type.endsWith("/oleobject")

    /** 관계의 대상 경로(소문자) — [part] 는 관계를 쓰는 부품 */
    fun target(
        part: String,
        target: String,
    ): String =
        try {
            URI(null, null, "/$part", null)
                .resolve(target.trim())
                .path
                .removePrefix("/")
                .lowercase()
        } catch (_: IllegalArgumentException) {
            throw rejected()
        }

    fun checkOle(raw: ByteArray) {
        val ole = OleFile.of(raw) ?: throw rejected()
        // 종류를 적지 않은 개체는 속이 비었을 때만 — 여는 프로그램이 본문에 적힌 이름으로 종류를 정한다
        val known = ole.clsid in KNOWN || (ole.clsid == NO_CLASS && ole.names.isEmpty())
        if (!known || MACROS.any { it in ole.names }) throw rejected()
    }

    fun rejected() = ApiException.invalid("매크로나 파일을 통째로 넣은 개체가 있는 문서는 올릴 수 없습니다.")
}
