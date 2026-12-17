package backoffice.audit

import backoffice.crypto.CryptoAlgorithm
import backoffice.crypto.Hmac
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * 기대값은 OpenSSL 로 따로 계산했다 (OpenSSL 3.5.9).
 * - HMAC-SHA384 — 키 00 01 … 2f (48바이트): `printf '%s' "<prevHash><레코드>" | openssl dgst -sha384 -mac HMAC -macopt hexkey:000102…2f`
 * - 옛 HMAC-SHA256 — 키 00 01 … 1f (32바이트): 같은 명령에 `-sha256` (2026-12-17 전 줄)
 */
class AuditChainHasherTest {
    private val legacyKey = Hmac.of(ByteArray(32) { it.toByte() }, CryptoAlgorithm.HMAC_SHA256)
    private val h = AuditChainHasher(Hmac.of(ByteArray(48) { it.toByte() }), legacyKey)
    private val r1 =
        """{"action":"LOGIN","actor":"admin01","occurredAt":"2026-10-27T01:03:21Z","method":"POST","request":{"password":"<비밀번호>"},"result":"SUCCESS"}"""
    private val r2 =
        """{"action":"/api/users/delete","actor":"admin01","occurredAt":"2026-10-27T01:20:00Z","method":"POST","request":{"id":"123"},"result":"SUCCESS"}"""
    private val hash1 = "c0f59a5855f3a5d6244ccfcd6fa921a28574efcf68776efd554a1bc55750b2c3a9d1749ba39be8836083cc5bbd8e943c"
    private val hash2 = "4939bf8f7510a486af92ba721c62fd5ce5db0aa4b9917274df754cfd653c0682d59a24759c12070eb099aa68fc0d70d8"

    /** 옛 줄 — HMAC-SHA256 (16진수 64자) */
    private val legacy1 = "6b5598e5fc898908bec59321c8d768242e80b195c770ebef0d4c5c1cb1a2e027"
    private val legacy2 = "f7c7535b506ae536731362415ee47f9fcb2018fc2297c8ba54707eaac36a28f6"

    @Test
    fun `OpenSSL 로 따로 계산한 값과 같다 — HMAC-SHA384`() {
        assertEquals("e99c3db49592c93ddabd49ef1ec08b795d2a674a68a45f3dfbe6a3f3675dcaa4c62970fbf0c426f1fd89dcc632fa070f", h.rowMac(r1))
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
    fun `옛 HMAC-SHA256 줄은 옛 키로 확인하고, 그 뒤에 HMAC-SHA384 줄이 이어진다`() {
        val next = h.hash(legacy2, r1)
        val rows =
            listOf(
                AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, legacy1),
                AuditChainHasher.Row(2, r2, legacy1, legacy2),
                AuditChainHasher.Row(3, r1, legacy2, next),
            )
        assertEquals(96, next.length)
        assertNull(h.firstBroken(rows.asSequence(), setOf(AuditChainHasher.GENESIS)))
        // 옛 키가 없으면 옛 줄을 확인할 수 없다
        assertEquals(1L, AuditChainHasher(Hmac.of(ByteArray(48) { it.toByte() })).firstBroken(rows.asSequence(), setOf(AuditChainHasher.GENESIS)))
    }

    @Test
    fun `HMAC-SHA384 줄 뒤에 HMAC-SHA256 줄을 끼워 넣으면 어긋난 것으로 본다 — 옛 방식으로 되돌리지 못한다`() {
        val downgraded = legacyKey.macHex(hash1.toByteArray(Charsets.US_ASCII) + r2.toByteArray(Charsets.UTF_8))
        val rows = listOf(AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1), AuditChainHasher.Row(2, r2, hash1, downgraded))
        assertEquals(2L, h.firstBroken(rows.asSequence(), setOf(AuditChainHasher.GENESIS)))
    }

    @Test
    fun `대기 표의 rowMac — 새 값과 배포 전에 쌓인 옛 값을 모두 확인하고, 고친 레코드는 거절한다`() {
        assertTrue(h.rowMatches(r1, h.rowMac(r1)))
        assertTrue(h.rowMatches(r1, "fa202a8c66f5613dfd49e6d93f5706892e2f3277d61e8faaaad970dce5f60a87"))
        assertFalse(h.rowMatches(r2, h.rowMac(r1)))
        assertFalse(h.rowMatches(r1, "abc"))
    }

    @Test
    fun `짝 없는 서로게이트는 거부한다`() {
        assertThrows<AuditChainHasher.InvalidRecordException> { h.rowMac("{\"a\":\"\uD800\"}") }
    }
}
