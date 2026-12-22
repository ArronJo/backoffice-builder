package backoffice.audit

import backoffice.crypto.CryptoAlgorithm
import backoffice.crypto.Hmac
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 감사 로그 체인 해시 — docs/09. 감사 로그/02. 레코드.md §4.
 * 계산 대상은 저장한 레코드 문자열 그대로다 — 다시 직렬화하지 않는다 (§4-9).
 * `rowMac` = HMAC(키, 레코드 UTF-8), `hash` = HMAC(키, `prevHash` ‖ 레코드 UTF-8). 16진수 소문자 (§4-10).
 *
 * 키는 여러 개 — 키 번호(kid)로 가린다 (docs/10. 암호화/03. 해시.md §3). 새 줄은 [activeKid] 키(HMAC-SHA384, 96자)로 계산하고
 * 줄마다 그 kid 를 함께 적는다. 옛 줄은 적힌 kid 의 키로 확인만 한다.
 * kid 칸이 생기기 전(V30 전)의 줄은 kid 가 비어 있다 — 길이로 정한다: 64자는 HMAC-SHA256 키, 96자는 가장 작은 HMAC-SHA384 kid.
 * kid 는 줄을 따라 **커지기만** 한다 — 뒤 줄의 kid 가 앞 줄보다 작으면 어긋난 것으로 본다 (옛 키로 되돌려 끼워 넣지 못하게).
 * [kidFrom] 은 설정(`backoffice.keys.hmac-kid-from`)에 적은 교체 시점 — kid → 그 kid 로 계산한 **첫 줄의 hash**. 더 작은 kid 의 줄 다음에는 반드시 그 줄이 와야 한다.
 * 줄 번호(seq)로 적지 않는다 — seq 는 HMAC 계산 대상이 아니라 DB 를 고칠 수 있는 사람이 옮길 수 있다 (보안 점검, 2026-12-22).
 * DB 밖(설정)에 두는 까닭: DB 를 고칠 수 있는 사람이 DB 안의 표시는 지우거나 다시 만들 수 있다 (docs/10. 암호화/03. 해시.md §3-10).
 */
class AuditChainHasher(
    private val keys: Map<Int, Hmac>,
    val activeKid: Int,
    private val kidFrom: Map<Int, String> = emptyMap(),
) {
    private val hmac: Hmac = keys[activeKid] ?: throw IllegalArgumentException("hmac-active-kid $activeKid 의 감사 로그 키가 없다 — 읽은 kid: ${keys.keys.sorted()}")
    private val legacyKid: Int?
    private val firstSha384Kid: Int

    init {
        require(hmac.algorithm == CryptoAlgorithm.HMAC_SHA384) { "hmac-active-kid $activeKid 는 HMAC-SHA384 키여야 한다 — 새 줄은 HMAC-SHA384 로만 계산한다" }
        require(keys.values.all { it.algorithm == CryptoAlgorithm.HMAC_SHA384 || it.algorithm == CryptoAlgorithm.HMAC_SHA256 }) { "감사 로그 키는 HMAC-SHA384 또는 옛 HMAC-SHA256 이다" }
        val legacy = keys.filterValues { it.algorithm == CryptoAlgorithm.HMAC_SHA256 }.keys
        require(legacy.size <= 1) { "옛 HMAC-SHA256 감사 로그 키는 하나다 — 읽은 kid: ${legacy.sorted()}" }
        legacyKid = legacy.firstOrNull()
        firstSha384Kid = keys.filterValues { it.algorithm == CryptoAlgorithm.HMAC_SHA384 }.keys.min()
        for ((kid, first) in kidFrom) {
            require(kid in keys) { "hmac-kid-from 의 kid $kid 의 감사 로그 키가 없다 — 읽은 kid: ${keys.keys.sorted()}" }
            require(kid <= activeKid) { "hmac-kid-from 의 kid $kid 가 hmac-active-kid $activeKid 보다 크다 — 아직 쓰지 않은 kid 의 첫 줄은 적지 않는다" }
            require(
                HEX.matches(first) && first.length == keys.getValue(kid).hexLength,
            ) { "hmac-kid-from 의 kid $kid 값은 그 kid 로 계산한 첫 줄의 hash(16진수 소문자)여야 한다 — 줄 번호가 아니다. 읽은 값: $first" }
        }
    }

    class InvalidRecordException(
        message: String,
    ) : IllegalArgumentException(message)

    /** 읽은 키 — `kid 1 HMAC-SHA256 · kid 2 HMAC-SHA384 active-kid=2` */
    fun describe(): String = keys.toSortedMap().entries.joinToString(" · ") { (k, h) -> "kid $k ${h.algorithm.algorithmName}" } + " active-kid=$activeKid"

    /** 설정에서 읽은 kid (오름차순) */
    fun kids(): List<Int> = keys.keys.sorted()

    /** 키를 바꿨는데(지금 kid 보다 작은 kid 가 있다) 지금 kid 의 첫 줄을 설정에 적지 않았다 — 그 사이 옛 키로 끝쪽을 다시 쓰면 막지 못한다 */
    fun activeKidUnpinned(): Boolean = keys.keys.any { it < activeKid } && activeKid !in kidFrom

    fun rowMac(record: String): String = hmac.macHex(utf8(record))

    /**
     * 대기 표의 `rowMac` 확인 — [kid] 가 비었으면(V30 전에 쌓인 줄) 길이로 정한다.
     * **지금 kid 의 줄만** 받는다 — 옛 kid 키로 만든 대기 줄을 지금 키로 체인에 넣어 주면 옛 키만 가진 사람이 줄을 넣을 수 있다.
     * 그래서 키를 바꿀 때는 대기 표를 비운 뒤 바꾼다 (docs/10. 암호화/03. 해시.md §3-5-1)
     */
    fun rowMatches(
        record: String,
        rowMac: String,
        kid: Int?,
    ): Boolean {
        if (kidOf(kid, rowMac) != activeKid) return false
        val h = keyFor(kid, rowMac) ?: return false
        return runCatching { h.macHex(utf8(record)) == rowMac }.getOrDefault(false)
    }

    /** 줄의 kid — 적혀 있으면 그것, 비었으면 길이로 (V30 전 줄) */
    fun kidOf(
        kid: Int?,
        value: String,
    ): Int? =
        kid ?: when (value.length) {
            HEX_384 -> firstSha384Kid
            HEX_256 -> legacyKid
            else -> null
        }

    private fun keyFor(
        kid: Int?,
        value: String,
    ): Hmac? = kidOf(kid, value)?.let(keys::get)?.takeIf { it.hexLength == value.length }

    /** 새 줄의 hash — [activeKid] 키로 계산한다. 줄에는 [activeKid] 를 함께 적는다 */
    fun hash(
        prevHash: String,
        record: String,
    ): String {
        require(HEX.matches(prevHash)) { "prevHash 는 16진수 소문자 64자 또는 96자다" }
        return hmac.macHex(prevHash.toByteArray(Charsets.US_ASCII) + utf8(record))
    }

    /** 체인 한 줄 — [seq] 는 체인 순서, [kid] 는 hash 를 계산한 키 (V30 전 줄은 null) */
    data class Row(
        val seq: Long,
        val record: String,
        val prevHash: String,
        val hash: String,
        val kid: Int? = null,
    )

    /**
     * 차례로 이어진 줄들을 검증한다. 첫 줄의 `prevHash` 와 번호는 [firstPrev](prevHash → 첫 줄 번호) 여야 한다 —
     * 정리 전이면 [GENESIS] · 1, 정리 뒤면 가장 최근 정리 기록의 "지운 마지막 줄의 hash" · 그 번호 + 1 (docs/09. 감사 로그/01. 요구사항.md §5-6).
     * 번호는 1씩 커져야 한다. [kidFrom] 의 kid 로 넘어가는 줄은 설정에 적은 그 줄이어야 하고, 넘어가지 않은 채 끝나도 어긋난 것이다
     * (정리로 앞 kid 의 줄이 모두 지워졌으면 견줄 것이 없다).
     * @return 처음 어긋난 줄의 seq, 모두 맞으면 null
     */
    fun firstBroken(
        rows: Sequence<Row>,
        firstPrev: Map<String, Long>,
    ): Long? {
        var prev: Row? = null
        var lastKid = 0
        for (r in rows) {
            val okPrev = prev?.let { r.prevHash == it.hash && r.seq == it.seq + 1 } ?: (firstPrev[r.prevHash] == r.seq)
            if (!okPrev) return r.seq
            val kid = kidOf(r.kid, r.hash)
            if (kid == null || kid < lastKid || !matches(kid, r)) return r.seq
            if (prev != null && kidFrom.any { (k, first) -> k in lastKid + 1..kid && r.hash != first }) return r.seq
            lastKid = kid
            prev = r
        }
        return prev?.seq?.takeIf { kidFrom.keys.any { it > lastKid } }
    }

    private fun matches(
        kid: Int,
        r: Row,
    ): Boolean {
        val h = keyFor(kid, r.hash) ?: return false
        return runCatching { HEX.matches(r.prevHash) && h.macHex(r.prevHash.toByteArray(Charsets.US_ASCII) + utf8(r.record)) == r.hash }.getOrDefault(false)
    }

    companion object {
        /** 체인 첫 줄의 prevHash — `0` 64개 (docs/09. 감사 로그/01. 요구사항.md §1-6) */
        val GENESIS: String = "0".repeat(64)
        private val HEX = Regex("^([0-9a-f]{64}|[0-9a-f]{96})$")
        private const val HEX_256 = 64
        private const val HEX_384 = 96

        /** 로그에 찍을 hash — 8글자마다 `:` 로 끊는다. 숫자가 9자리 넘게 이어지면 로그 마스킹이 전화번호로 보고 가려 견줄 수 없게 된다 */
        fun forLog(hash: String): String = hash.chunked(8).joinToString(":")

        /** 설정 `hmac-kid-from` 의 `<kid>:<첫 줄의 hash>` 목록 — 모양이 틀리거나 같은 kid 가 둘이면 IllegalArgumentException (기동을 막는다) */
        fun parseKidFrom(values: List<String>): Map<Int, String> {
            val pairs =
                values.filter { it.isNotBlank() }.map { v ->
                    val parts = v.trim().split(":")
                    val kid = parts.getOrNull(0)?.toIntOrNull()
                    require(
                        parts.size == 2 && kid != null && HEX.matches(parts[1]),
                    ) { "backoffice.keys.hmac-kid-from 값은 <kid>:<그 kid 로 계산한 첫 줄의 hash> 다 (2026-12-22 전: 줄 번호) — 읽은 값: $v" }
                    kid to parts[1]
                }
            require(pairs.map { it.first }.toSet().size == pairs.size) { "backoffice.keys.hmac-kid-from 에 같은 kid 가 둘 이상이다 — $values" }
            return pairs.toMap()
        }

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
