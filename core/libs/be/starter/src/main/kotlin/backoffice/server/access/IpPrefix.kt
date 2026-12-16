package backoffice.server.access

import java.net.Inet6Address
import java.net.InetAddress

/**
 * 주소를 묶는 단위 (보안 스캔, 2026-12-11).
 * IPv6 는 한 사용자가 /64 안의 주소를 마음대로 바꿔 쓸 수 있어, 주소 하나씩 세면 집계 · 자동 차단을 비켜 간다 — /64 로 묶는다.
 * 이름 조회를 하지 않는다 — 주소 글자(리터럴)만 읽는다
 */
object IpPrefix {
    private const val V6_PREFIX_BITS = 64
    private const val V4_GROUP_BITS = 24
    private const val BYTE_BITS = 8
    private const val BYTE = 0xFF

    /** 집계 · 자동 차단의 키 — IPv6 는 /64 대역, 그 밖은 주소 그대로 */
    fun key(ip: String): String = v6(ip)?.let { masked(it, V6_PREFIX_BITS) } ?: ip

    /** 거절 묶음 기록의 키 — IPv4 /24 · IPv6 /64 (주소가 바뀌어도 줄이 늘지 않게) */
    fun group(ip: String): String {
        val a = literal(ip) ?: return ip
        return if (a is Inet6Address) masked(a, V6_PREFIX_BITS) else masked(a, V4_GROUP_BITS)
    }

    private fun v6(ip: String): InetAddress? = literal(ip)?.takeIf { it is Inet6Address }

    private fun literal(ip: String): InetAddress? = runCatching { InetAddress.ofLiteral(ip) }.getOrNull()

    private fun masked(
        a: InetAddress,
        bits: Int,
    ): String {
        val b = a.address.copyOf()
        for (i in b.indices) {
            val keep = (bits - i * BYTE_BITS).coerceIn(0, BYTE_BITS)
            b[i] = (b[i].toInt() and (BYTE shl (BYTE_BITS - keep)) and BYTE).toByte()
        }
        return "${InetAddress.getByAddress(b).hostAddress}/$bits"
    }
}
