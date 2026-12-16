package backoffice.audit

import backoffice.crypto.HmacSha256
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * 기대값은 OpenSSL 로 따로 계산했다 — 키 00 01 … 1f (32바이트):
 * `printf '%s' "<prevHash><레코드>" | openssl dgst -sha256 -mac HMAC -macopt hexkey:000102…1f` (OpenSSL 4.1.0)
 */
class AuditChainHasherTest {
    private val h = AuditChainHasher(HmacSha256.of(ByteArray(32) { it.toByte() }))
    private val r1 =
        """{"action":"LOGIN","actor":"admin01","occurredAt":"2026-10-27T01:03:21Z","method":"POST","request":{"password":"<비밀번호>"},"result":"SUCCESS"}"""
    private val r2 =
        """{"action":"/api/users/delete","actor":"admin01","occurredAt":"2026-10-27T01:20:00Z","method":"POST","request":{"id":"123"},"result":"SUCCESS"}"""
    private val hash1 = "6b5598e5fc898908bec59321c8d768242e80b195c770ebef0d4c5c1cb1a2e027"
    private val hash2 = "f7c7535b506ae536731362415ee47f9fcb2018fc2297c8ba54707eaac36a28f6"

    @Test
    fun `OpenSSL 로 따로 계산한 값과 같다`() {
        assertEquals("fa202a8c66f5613dfd49e6d93f5706892e2f3277d61e8faaaad970dce5f60a87", h.rowMac(r1))
        assertEquals(hash1, h.hash(AuditChainHasher.GENESIS, r1))
        assertEquals(hash2, h.hash(hash1, r2))
    }

    @Test
    fun `한 글자를 고치면 그 줄부터 어긋난다`() {
        val rows = listOf(AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1), AuditChainHasher.Row(2, r2, hash1, hash2))
        assertNull(h.firstBroken(rows.asSequence(), setOf(AuditChainHasher.GENESIS)))
        val tampered = listOf(rows[0], rows[1].copy(record = r2.replace("123", "124")))
        assertEquals(2L, h.firstBroken(tampered.asSequence(), setOf(AuditChainHasher.GENESIS)))
        // 앞부분을 정리 기록 없이 지우면 첫 줄의 prevHash 가 0×64 도 정리 기록 값도 아니다 (§5-6)
        assertEquals(2L, h.firstBroken(rows.drop(1).asSequence(), setOf(AuditChainHasher.GENESIS)))
        assertNull(h.firstBroken(rows.drop(1).asSequence(), setOf(AuditChainHasher.GENESIS, hash1)))
    }

    @Test
    fun `짝 없는 서로게이트는 거부한다`() {
        assertThrows<AuditChainHasher.InvalidRecordException> { h.rowMac("{\"a\":\"\uD800\"}") }
    }
}
