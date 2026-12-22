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
    private val key2 = Hmac.of(ByteArray(48) { it.toByte() })
    private val h = AuditChainHasher(mapOf(1 to legacyKey, 2 to key2), activeKid = 2)

    /** 키를 바꾼 뒤 — kid 3 (다른 값) 을 새 키로 */
    private val key3 = Hmac.of(ByteArray(48) { (it + 100).toByte() })
    private val rotated = AuditChainHasher(mapOf(1 to legacyKey, 2 to key2, 3 to key3), activeKid = 3)
    private val r1 =
        """{"action":"LOGIN","actor":"admin01","occurredAt":"2026-10-27T01:03:21Z","method":"POST","request":{"password":"<비밀번호>"},"result":"SUCCESS"}"""
    private val r2 =
        """{"action":"/api/users/delete","actor":"admin01","occurredAt":"2026-10-27T01:20:00Z","method":"POST","request":{"id":"123"},"result":"SUCCESS"}"""
    private val hash1 = "c0f59a5855f3a5d6244ccfcd6fa921a28574efcf68776efd554a1bc55750b2c3a9d1749ba39be8836083cc5bbd8e943c"
    private val hash2 = "4939bf8f7510a486af92ba721c62fd5ce5db0aa4b9917274df754cfd653c0682d59a24759c12070eb099aa68fc0d70d8"

    private val start = mapOf(AuditChainHasher.GENESIS to 1L)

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
        assertNull(h.firstBroken(rows.asSequence(), start))
        val tampered = listOf(rows[0], rows[1].copy(record = r2.replace("123", "124")))
        assertEquals(2L, h.firstBroken(tampered.asSequence(), start))
        // 앞부분을 정리 기록 없이 지우면 첫 줄의 prevHash 가 0×64 도 정리 기록 값도 아니다 (§5-6)
        assertEquals(2L, h.firstBroken(rows.drop(1).asSequence(), start))
        assertNull(h.firstBroken(rows.drop(1).asSequence(), mapOf(AuditChainHasher.GENESIS to 1L, hash1 to 2L)))
    }

    @Test
    fun `줄 번호가 1부터 1씩 커지지 않으면 어긋난 것으로 본다`() {
        val rows = listOf(AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1), AuditChainHasher.Row(2, r2, hash1, hash2))
        assertEquals(-99L, h.firstBroken(rows.map { it.copy(seq = it.seq - 100) }.asSequence(), start))
        assertEquals(3L, h.firstBroken(listOf(rows[0], rows[1].copy(seq = 3)).asSequence(), start))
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
        assertNull(h.firstBroken(rows.asSequence(), start))
        // 옛 키가 없으면 옛 줄을 확인할 수 없다
        assertEquals(1L, AuditChainHasher(mapOf(2 to key2), activeKid = 2).firstBroken(rows.asSequence(), start))
    }

    @Test
    fun `HMAC-SHA384 줄 뒤에 HMAC-SHA256 줄을 끼워 넣으면 어긋난 것으로 본다 — 옛 방식으로 되돌리지 못한다`() {
        val downgraded = legacyKey.macHex(hash1.toByteArray(Charsets.US_ASCII) + r2.toByteArray(Charsets.UTF_8))
        val rows = listOf(AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1), AuditChainHasher.Row(2, r2, hash1, downgraded))
        assertEquals(2L, h.firstBroken(rows.asSequence(), start))
    }

    @Test
    fun `대기 표의 rowMac — 지금 kid 로 만든 줄만 받고, 고친 레코드는 거절한다`() {
        assertTrue(h.rowMatches(r1, h.rowMac(r1), 2))
        assertTrue(h.rowMatches(r1, h.rowMac(r1), null))
        assertFalse(h.rowMatches(r2, h.rowMac(r1), 2))
        assertFalse(h.rowMatches(r1, "abc", null))
        // 옛 HMAC-SHA256 키(kid 1)로 맞게 만든 대기 줄도 지금 kid 가 아니므로 거절한다
        val legacyMac = "fa202a8c66f5613dfd49e6d93f5706892e2f3277d61e8faaaad970dce5f60a87"
        assertEquals(legacyMac, legacyKey.macHex(r1.toByteArray(Charsets.UTF_8)))
        assertFalse(h.rowMatches(r1, legacyMac, null))
        assertFalse(h.rowMatches(r1, legacyMac, 1))
        // 키를 바꾼 뒤 — 물러난 kid 2 키로 맞게 만든 대기 줄은 거절한다 (그 키만 가진 사람이 줄을 넣지 못하게)
        assertFalse(rotated.rowMatches(r1, h.rowMac(r1), 2))
        assertFalse(rotated.rowMatches(r1, h.rowMac(r1), null))
        assertTrue(rotated.rowMatches(r1, rotated.rowMac(r1), 3))
    }

    @Test
    fun `교체 시점(설정) 뒤의 끝쪽을 물러난 kid 키로 다시 쓰면 어긋난 것으로 본다`() {
        val pinned = AuditChainHasher(mapOf(1 to legacyKey, 2 to key2, 3 to key3), activeKid = 3, kidFrom = mapOf(3 to rotated.hash(hash2, r1)))
        val h3 = rotated.hash(hash2, r1)
        val chain =
            listOf(
                AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1, kid = 2),
                AuditChainHasher.Row(2, r2, hash1, hash2, kid = 2),
                AuditChainHasher.Row(3, r1, hash2, h3, kid = 3),
            )
        // 정상 교체 — 3번부터 kid 3
        assertNull(pinned.firstBroken(chain.asSequence(), start))
        // kid 2 키만 가진 사람이 3번부터를 kid 2 로 다시 쓴다 — kid 는 줄지 않으므로 설정이 없으면 통과한다
        val rewritten = listOf(chain[0], chain[1], AuditChainHasher.Row(3, r2, hash2, h.hash(hash2, r2), kid = 2))
        assertNull(rotated.firstBroken(rewritten.asSequence(), start))
        assertEquals(3L, pinned.firstBroken(rewritten.asSequence(), start))
        // kid 칸을 비워 길이로 kid 를 정하게 해도 같다 (96자 → 가장 작은 HMAC-SHA384 kid 2)
        assertEquals(3L, pinned.firstBroken(rewritten.map { it.copy(kid = null) }.asSequence(), start))
        // 옛 HMAC-SHA256 키(kid 1)로 다시 써도 같다
        val legacyTail =
            listOf(chain[0], chain[1], AuditChainHasher.Row(3, r2, hash2, legacyKey.macHex(hash2.toByteArray(Charsets.US_ASCII) + r2.toByteArray(Charsets.UTF_8)), kid = 1))
        assertEquals(3L, pinned.firstBroken(legacyTail.asSequence(), start))
        // 줄 번호를 옮겨도 통과하지 못한다 — 교체 시점은 번호가 아니라 줄의 hash 다 (보안 점검, 2026-12-22)
        for (shift in listOf(-100L, -1L, 100L)) {
            val moved = rewritten.map { it.copy(seq = it.seq + shift) }
            assertEquals(1 + shift, pinned.firstBroken(moved.asSequence(), start))
            // 첫 줄 번호까지 맞다고 속여도(정리 기록 위조) 마지막에 걸린다
            assertEquals(3 + shift, pinned.firstBroken(moved.asSequence(), mapOf(AuditChainHasher.GENESIS to 1 + shift)))
        }
        // 위조한 줄 뒤에 서버가 지금 키로 줄을 이어 붙여도 kid 3 의 첫 줄이 달라 걸린다
        val forged = h.hash(hash2, r2)
        val blended = rewritten + AuditChainHasher.Row(4, r1, forged, rotated.hash(forged, r1), kid = 3)
        assertEquals(4L, pinned.firstBroken(blended.asSequence(), start))
        // 정리로 앞 kid 의 줄이 모두 지워진 뒤에는 견줄 줄이 없다 — 남은 줄만 본다
        val h4 = rotated.hash(h3, r2)
        assertNull(pinned.firstBroken(sequenceOf(AuditChainHasher.Row(4, r2, h3, h4, kid = 3)), mapOf(h3 to 4L)))
        assertFalse(pinned.activeKidUnpinned())
        assertTrue(rotated.activeKidUnpinned())
        assertFalse(AuditChainHasher(mapOf(2 to key2), activeKid = 2).activeKidUnpinned())
    }

    @Test
    fun `설정 검사 — 교체 시점이 틀리면 거절한다`() {
        val keys = mapOf(1 to legacyKey, 2 to key2, 3 to key3)
        // 키 없는 kid · 지금 kid 보다 큰 kid · 그 kid 의 hash 길이가 아님
        assertThrows<IllegalArgumentException> { AuditChainHasher(keys, activeKid = 3, kidFrom = mapOf(4 to hash1)) }
        assertThrows<IllegalArgumentException> { AuditChainHasher(keys, activeKid = 2, kidFrom = mapOf(3 to hash1)) }
        assertThrows<IllegalArgumentException> { AuditChainHasher(keys, activeKid = 3, kidFrom = mapOf(3 to legacy1)) }
        AuditChainHasher(keys, activeKid = 3, kidFrom = mapOf(2 to hash1, 3 to hash2))
        // 설정 글자 — `<kid>:<첫 줄의 hash>` 를 쉼표로. 옛 모양(줄 번호)은 기동을 막는다
        assertEquals(mapOf(2 to hash1, 3 to hash2), AuditChainHasher.parseKidFrom(listOf("2:$hash1", " 3:$hash2 ")))
        assertEquals(emptyMap<Int, String>(), AuditChainHasher.parseKidFrom(listOf("")))
        for (bad in listOf("2", "2:", "x:$hash1", "2:4715", "2:$hash1:3", "2=$hash1", "2:${hash1.uppercase()}")) {
            assertThrows<IllegalArgumentException>(bad) { AuditChainHasher.parseKidFrom(listOf(bad)) }
        }
        assertThrows<IllegalArgumentException> { AuditChainHasher.parseKidFrom(listOf("2:$hash1", "2:$hash2")) }
    }

    @Test
    fun `키를 바꾸면 그 뒤 줄은 새 kid 로 계산하고, 옛 줄은 적힌 kid 의 키로 확인한다`() {
        val h3 = rotated.hash(hash2, r1)
        val rows =
            listOf(
                AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, legacy1),
                AuditChainHasher.Row(2, r2, legacy1, legacy2),
                AuditChainHasher.Row(3, r1, legacy2, h.hash(legacy2, r1), kid = 2),
            )
        assertNull(rotated.firstBroken(rows.asSequence(), start))
        val chain =
            listOf(
                AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1),
                AuditChainHasher.Row(2, r2, hash1, hash2, kid = 2),
                AuditChainHasher.Row(3, r1, hash2, h3, kid = 3),
            )
        assertEquals(3, rotated.activeKid)
        assertNull(rotated.firstBroken(chain.asSequence(), start))
        // 옛 키(kid 2)를 빼면 그 줄을 확인할 수 없다
        assertEquals(1L, AuditChainHasher(mapOf(3 to key3), activeKid = 3).firstBroken(chain.asSequence(), start))
        // 적힌 kid 를 다른 키로 바꾸면 어긋난다
        assertEquals(3L, rotated.firstBroken(chain.mapIndexed { i, r -> if (i == 2) r.copy(kid = 2) else r }.asSequence(), start))
    }

    @Test
    fun `kid 가 앞 줄보다 작은 줄은 어긋난 것으로 본다 — 옛 키로 되돌려 끼워 넣지 못한다`() {
        val h3 = rotated.hash(hash1, r2)
        val back = h.hash(h3, r1)
        val rows =
            listOf(
                AuditChainHasher.Row(1, r1, AuditChainHasher.GENESIS, hash1, kid = 2),
                AuditChainHasher.Row(2, r2, hash1, h3, kid = 3),
                AuditChainHasher.Row(3, r1, h3, back, kid = 2),
            )
        assertEquals(3L, rotated.firstBroken(rows.asSequence(), start))
    }

    @Test
    fun `설정 검사 — 지금 kid 의 키가 없거나 HMAC-SHA384 가 아니면 거절한다`() {
        assertThrows<IllegalArgumentException> { AuditChainHasher(mapOf(2 to key2), activeKid = 3) }
        assertThrows<IllegalArgumentException> { AuditChainHasher(mapOf(1 to legacyKey, 2 to key2), activeKid = 1) }
        assertEquals("kid 1 HMAC-SHA256 · kid 2 HMAC-SHA384 active-kid=2", h.describe())
    }

    @Test
    fun `짝 없는 서로게이트는 거부한다`() {
        assertThrows<AuditChainHasher.InvalidRecordException> { h.rowMac("{\"a\":\"\uD800\"}") }
    }
}
