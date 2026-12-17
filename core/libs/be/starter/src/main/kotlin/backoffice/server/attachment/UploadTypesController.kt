package backoffice.server.attachment

import backoffice.server.auth.MinRole
import backoffice.server.web.BackofficeApi
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** 지금 올릴 수 있는 첨부 형식 — 올리기 화면의 안내 · 파일 고르기 칸에 쓴다. 판정은 업로드 때 서버가 다시 한다 (docs/21. 파일 저장.md §4-8) */
@RestController
class UploadTypesController(
    private val types: UploadTypeSettings,
) {
    data class View(
        /** 파일 고르기 칸의 accept 값 — `.jpg,.jpeg,.png` */
        val accept: String,
        val exts: List<String>,
    )

    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/attachment-types")
    fun view(): View {
        val exts = types.enabled().flatMap { it.exts }
        return View(exts.joinToString(",") { ".$it" }, exts)
    }
}
