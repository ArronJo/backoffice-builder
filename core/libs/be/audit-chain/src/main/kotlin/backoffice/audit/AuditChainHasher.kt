package backoffice.audit

import backoffice.crypto.HmacSha256
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 감사 로그 체인 해시 — docs/09. 감사 로그/02. 레코드.md §4.
 * 계산 대상은 저장한 레코드 문자열 그대로다 — 다시 직렬화하지 않는다 (§4-9).
 * `rowMac` = HMAC-SHA256(레코드 UTF-8), `hash` = HMAC-SHA256(`prevHash` 64자 ‖ 레코드 UTF-8). 둘 다 16진수 소문자 64자 (§4-10).
 */
class AuditChainHasher(
    private val hmac: HmacSha256,
) {
    class InvalidRecordException(
        message: String,
    ) : IllegalArgumentException(message)

    fun rowMac(record: String): String = hmac.macHex(utf8(record))

    fun hash(
        prevHash: String,
        record: String,
    ): String {
        require(HEX64.matches(prevHash)) { "prevHash 는 16진수 소문자 64자다" }
        return hmac.macHex(prevHash.toByteArray(Charsets.US_ASCII) + utf8(record))
    }

    /** 체인 한 줄 — [seq] 는 체인 순서 */
    data class Row(
        val seq: Long,
        val record: String,
        val prevHash: String,
        val hash: String,
    )

    /**
     * 차례로 이어진 줄들을 검증한다. 첫 줄의 `prevHash` 는 [expectedFirstPrev] 여야 한다 —
     * 정리 전이면 [GENESIS], 정리 뒤면 가장 최근 정리 기록의 "지운 마지막 줄의 hash" (docs/09. 감사 로그/01. 요구사항.md §5-6).
     * @return 처음 어긋난 줄의 seq, 모두 맞으면 null
     */
    fun firstBroken(
        rows: Sequence<Row>,
        expectedFirstPrev: Set<String>,
    ): Long? {
        var prev: String? = null
        for (r in rows) {
            val okPrev = if (prev == null) r.prevHash in expectedFirstPrev else r.prevHash == prev
            if (!okPrev) return r.seq
            val ok = runCatching { hash(r.prevHash, r.record) == r.hash }.getOrDefault(false)
            if (!ok) return r.seq
            prev = r.hash
        }
        return null
    }

    companion object {
        /** 체인 첫 줄의 prevHash — `0` 64개 (docs/09. 감사 로그/01. 요구사항.md §1-6) */
        val GENESIS: String = "0".repeat(64)
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        /** 짝 없는 서로게이트는 거부한다 — `?` 로 바꾸면 다른 문자열과 같은 바이트가 될 수 있다 (§4-13) */
        fun utf8(record: String): ByteArray {
            val enc =
                Charsets.UTF_8
                    .newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
            val buf: ByteBuffer =
                try {
                    enc.encode(CharBuffer.wrap(record))
                } catch (_: CharacterCodingException) {
                    throw InvalidRecordException("UTF-8 로 바꿀 수 없는 레코드 (짝 없는 서로게이트)")
                }
            return ByteArray(buf.remaining()).also(buf::get)
        }
    }
}
