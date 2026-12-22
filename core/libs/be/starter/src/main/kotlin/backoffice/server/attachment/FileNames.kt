package backoffice.server.attachment

import backoffice.server.web.ApiException

/**
 * 파일 이름 글자 규칙 (docs/21. 파일 저장.md §4-10) — 올린 파일 · 압축 안 항목 · 메일 첨부 이름에 같이 건다.
 * Windows 가 파일 이름에 받지 않는 글자(`\ / : * ? " < > |`) · 제어 글자 · 서식 글자(U+202E 등)가 있으면 거절한다.
 * 이런 글자는 검사기와 푸는 프로그램 · 메일 프로그램이 이름을 다르게 읽게 만든다 — `run.e\xe` 를 검사기는 확장자 없는 이름으로,
 * 메일 프로그램은 `run.exe` 로 읽는다 (보안 점검 2026-12-22, 사용자 결정 — 모든 업로드 파일 이름에 같은 규칙).
 */
internal object FileNames {
    private const val FORBIDDEN = "\\/:*?\"<>|"

    /** 파일 이름 한 조각(폴더 구분 없이)을 판정한다 — [where] 는 안내 문구의 앞부분 */
    fun check(
        name: String,
        where: String,
    ) {
        if (name.any { it in FORBIDDEN || it.isISOControl() } ||
            name.codePoints().anyMatch { Character.getType(it).toByte() == Character.FORMAT }
        ) {
            throw ApiException.invalid("${where}파일 이름에 쓸 수 없는 글자(\\ / : * ? \" < > | 또는 제어 · 서식 글자)가 있어 올릴 수 없습니다.")
        }
    }
}
