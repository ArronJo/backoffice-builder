package backoffice.server.web

/**
 * 비밀번호 봉투 — ML-KEM-1024 로 감싼 비밀값(`kem`)과 그 비밀값으로 AES-256-GCM 암호화한 내용(`iv` · `data`) (docs/03. 로그인.md §5-1).
 * 내용은 JSON 이고 늘 1회용 번호(`nonce`)를 품는다 (§5-5). 감사 로그에는 `<비밀번호>` 로 남는다 (docs/09. 감사 로그/01. 요구사항.md §2-4).
 * 비밀번호가 오가는 모든 화면이 이 봉투를 쓴다 (§5-14).
 */
data class Sealed(
    val kem: String,
    val iv: String,
    val data: String,
)
