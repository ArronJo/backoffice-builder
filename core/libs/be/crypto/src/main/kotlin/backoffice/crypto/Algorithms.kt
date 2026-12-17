package backoffice.crypto

import java.security.MessageDigest
import java.security.Security
import javax.crypto.Cipher
import javax.crypto.Mac

/**
 * 공통 라이브러리가 쓰는 암호 알고리즘 목록 — 알고리즘 이름은 여기에만 적는다.
 * CBOM 은 이 목록으로 만든다 (docs/15. 품질 검사.md §4-3). primitive · functions 는 CycloneDX 1.6 의 값 이름이다.
 * 아래 [jca] 는 JDK 에 넘기는 이름이다 — 이 모듈의 다른 파일은 이 값을 읽어 쓴다.
 */
enum class CryptoAlgorithm(
    val algorithmName: String,
    val family: String,
    val primitive: String,
    val parameterSet: String?,
    val mode: String?,
    val functions: List<String>,
    val purpose: String,
    val jca: String,
    /**
     * NIST 양자내성 보안 등급(1 ~ 5, 0 = 어느 등급도 못 미침 — 양자 컴퓨터에 깨진다). 정할 근거가 없으면 null.
     * 등급 정의: NIST PQC 평가 기준 — 1 AES-128 키 탐색 · 2 SHA-256 충돌 탐색 · 3 AES-192 · 4 SHA-384 충돌 · 5 AES-256.
     * CBOM 의 `nistQuantumSecurityLevel` 로 나가고 도움말 화면이 0 이면 빨갛게 칠한다 (docs/15. 품질 검사.md §4-9)
     */
    val nistQuantumLevel: Int?,
) {
    AES_256_GCM("AES-256-GCM", "AES", "ae", "256", "gcm", listOf("encrypt", "decrypt"), "개인정보 암호화 · DB 백업 암호화 · 업로드 파일 암호화", "AES/GCM/NoPadding", 5),
    HMAC_SHA384("HMAC-SHA384", "HMAC", "mac", null, null, listOf("tag", "verify"), "감사 로그 체인 · 비밀번호 페퍼 · 서비스 서버 간 서명 (CNSA 2.0, 2026-12-17)", "HmacSHA384", null),

    /** 2026-12-17 전에 만든 감사 로그 체인 줄 · 비밀번호 해시를 확인할 때만 쓴다 — 새로 만들지 않는다 */
    HMAC_SHA256("HMAC-SHA256", "HMAC", "mac", null, null, listOf("verify"), "옛 감사 로그 체인 줄 · 옛 비밀번호 해시 확인만 (2026-12-17 전)", "HmacSHA256", null),
    ARGON2ID("Argon2id", "Argon2", "kdf", null, null, listOf("keyderive"), "비밀번호 저장", "Argon2id", null),
    ML_KEM_1024("ML-KEM-1024", "ML-KEM", "kem", "1024", null, listOf("keygen", "decapsulate"), "로그인 키 교환", "ML-KEM-1024", 5),
    SHA_384("SHA-384", "SHA-2", "hash", "384", null, listOf("digest"), "세션 번호 · 1회 권한 · 임시번호 · 첨부 지문 · 요청 지문 (CNSA 2.0, 2026-12-17)", "SHA-384", 4),
}

object Algorithms {
    val all: List<CryptoAlgorithm> = CryptoAlgorithm.entries

    /**
     * 이 모듈의 알고리즘을 지금 JDK 가 어느 암호 공급자(JCA provider)로 돌리는가 — `공급자 이름 버전` → 알고리즘 이름들.
     * 실행 중에 JDK 에 물어 얻는다 (도움말 화면, docs/16. 화면.md §1-24). Argon2id 는 JCA 를 거치지 않는다 — PasswordHasher.implementation()
     */
    fun providers(): Map<String, List<String>> {
        // KEM 은 키를 받을 때 공급자를 고른다 — 키 없이는 이 JDK 에서 그 서비스를 가장 먼저 내놓는 공급자(KEM.getInstance 가 고르는 순서)를 본다
        val kem = Security.getProviders("KEM.${CryptoAlgorithm.ML_KEM_1024.jca}")?.firstOrNull()
        return listOf(
            CryptoAlgorithm.AES_256_GCM to Cipher.getInstance(CryptoAlgorithm.AES_256_GCM.jca).provider.let { "${it.name} ${it.versionStr}" },
            CryptoAlgorithm.HMAC_SHA384 to Mac.getInstance(CryptoAlgorithm.HMAC_SHA384.jca).provider.let { "${it.name} ${it.versionStr}" },
            CryptoAlgorithm.HMAC_SHA256 to Mac.getInstance(CryptoAlgorithm.HMAC_SHA256.jca).provider.let { "${it.name} ${it.versionStr}" },
            CryptoAlgorithm.ML_KEM_1024 to (kem?.let { "${it.name} ${it.versionStr}" } ?: "확인 불가"),
            CryptoAlgorithm.SHA_384 to MessageDigest.getInstance(CryptoAlgorithm.SHA_384.jca).provider.let { "${it.name} ${it.versionStr}" },
        ).groupBy({ it.second }, { it.first.algorithmName })
    }
}
