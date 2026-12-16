package backoffice.server.web

import org.springframework.security.web.util.matcher.IpAddressMatcher
import java.net.InetAddress

/**
 * IP 허용 항목 읽기 — 설정 파일(`backoffice.access.allow`)과 접근 IP 관리 화면이 함께 쓴다 (docs/01. 접근 통제.md §1-3).
 * 받는 꼴: IP 하나(IPv4 · IPv6) · CIDR · IPv4 와일드카드(`10.1.2.*` → `/24`, `10.1.*.*` → `/16`).
 * 판정은 spring-security-web 의 IpAddressMatcher 가 한다. 여기서는 와일드카드를 CIDR 글자로 바꾸고,
 * IpAddressMatcher 에 넘기기 전에 **주소 글자(리터럴)인지** 만 본다 — 호스트 이름을 넘기면 DNS 를 조회하기 때문이다.
 */
object IpRules {
    /** 화면에서 더하는 항목의 가장 넓은 범위 — IPv4 /16, IPv6 /48 (§1-3) */
    const val SCREEN_MIN_PREFIX_V4 = 16
    const val SCREEN_MIN_PREFIX_V6 = 48

    private const val MAX_PREFIX_V4 = 32
    private const val MAX_PREFIX_V6 = 128
    private const val MAX_OCTET = 255

    private const val OCTET = "(0|[1-9][0-9]{0,2})"
    private val V4 = Regex("^$OCTET\\.$OCTET\\.$OCTET\\.$OCTET$")
    private val WILD_24 = Regex("^$OCTET\\.$OCTET\\.$OCTET\\.\\*$")
    private val WILD_16 = Regex("^$OCTET\\.$OCTET\\.\\*\\.\\*$")

    /** IPv6 리터럴에 나올 수 있는 글자만 — `:` 가 있으면 JDK 는 이름 조회 없이 IPv6 주소로만 읽는다 */
    private val V6_CHARS = Regex("^[0-9A-Fa-f:.]+$")
    private val PREFIX = Regex("^[0-9]{1,3}$")

    /** 읽은 항목 — [entry] 는 적은 그대로(앞뒤 공백만 뺌), [cidr] 은 판정에 쓰는 글자 */
    class Rule(
        val entry: String,
        val cidr: String,
        private val matcher: IpAddressMatcher,
    ) {
        fun matches(ip: String): Boolean = runCatching { matcher.matches(ip) }.getOrDefault(false)

        /** 화면에 보이는 범위 — `10.1.0.0 ~ 10.1.255.255 (65,536개)`. IP 하나면 그 주소 하나 */
        val range: String get() = range(cidr)
    }

    class Invalid(
        message: String,
    ) : IllegalArgumentException(message)

    /** 화면에서 더하는 항목 — 범위 넓이 제한을 건다. 틀리면 [Invalid] (화면에 보일 문구) */
    fun screen(raw: String): Rule = parse(raw, limitWidth = true)

    /** 설정 파일 항목 — 넓이 제한이 없다(이미 배포된 설정을 깨지 않게). 틀리면 기동을 막는다 */
    fun config(raw: String): Rule =
        try {
            parse(raw, limitWidth = false)
        } catch (e: Invalid) {
            throw IllegalStateException("backoffice.access.allow 항목을 읽지 못했다 — '$raw': ${e.message}", e)
        }

    fun parse(
        raw: String,
        limitWidth: Boolean,
    ): Rule {
        val entry = raw.trim()
        if (entry.isEmpty()) throw Invalid("IP 또는 범위를 입력하세요.")
        val cidr = if ('*' in entry) wildcard(entry) else literal(entry, limitWidth)
        val matcher =
            try {
                IpAddressMatcher(cidr)
            } catch (e: IllegalArgumentException) {
                throw Invalid("IP 주소 형식이 아닙니다.").apply { initCause(e) }
            }
        return Rule(entry, cidr, matcher)
    }

    /** `a.b.c.*` → `a.b.c.0/24`, `a.b.*.*` → `a.b.0.0/16`. 그 밖의 `*` 는 받지 않는다 */
    private fun wildcard(entry: String): String {
        WILD_24.matchEntire(entry)?.let { m ->
            val (a, b, c) = m.destructured
            if (octets(a, b, c)) return "$a.$b.$c.0/24"
        }
        WILD_16.matchEntire(entry)?.let { m ->
            val (a, b) = m.destructured
            if (octets(a, b)) return "$a.$b.0.0/16"
        }
        throw Invalid("* 는 IPv4 의 뒤쪽 칸(셋째 · 넷째)에만 쓸 수 있습니다. 예: 10.1.2.* · 10.1.*.*")
    }

    private fun literal(
        entry: String,
        limitWidth: Boolean,
    ): String {
        val parts = entry.split('/')
        if (parts.size > 2) throw Invalid("IP 주소 형식이 아닙니다.")
        val address = parts[0]
        val v4 =
            V4
                .matchEntire(address)
                ?.destructured
                ?.toList()
                ?.let { octets(*it.toTypedArray()) } == true
        val v6 = !v4 && ':' in address && V6_CHARS.matches(address)
        if (!v4 && !v6) throw Invalid("IP 주소 형식이 아닙니다. 호스트 이름은 쓸 수 없습니다.")
        if (parts.size == 1) return address
        val max = if (v4) MAX_PREFIX_V4 else MAX_PREFIX_V6
        val prefix = parts[1].takeIf(PREFIX::matches)?.toInt()?.takeIf { it in 0..max } ?: throw Invalid("범위(/ 뒤의 숫자)는 0 ~ $max 사이여야 합니다.")
        val min = if (v4) SCREEN_MIN_PREFIX_V4 else SCREEN_MIN_PREFIX_V6
        if (limitWidth && prefix < min) throw Invalid("범위가 너무 넓습니다. IPv4 는 /$SCREEN_MIN_PREFIX_V4 이상, IPv6 는 /$SCREEN_MIN_PREFIX_V6 이상으로 적으세요.")
        return "$address/$prefix"
    }

    /**
     * CIDR 의 첫 주소 ~ 끝 주소. [cidr] 은 [parse] 를 거친 글자라 주소 리터럴이다 — getByName 이 이름 조회를 하지 않는다.
     * 앞 prefix 비트는 그대로 두고, 뒤 비트를 모두 0(첫 주소) · 모두 1(끝 주소)로 채운다
     */
    fun range(cidr: String): String {
        val parts = cidr.split('/')
        val bytes = InetAddress.getByName(parts[0]).address
        if (parts.size == 1) return InetAddress.getByAddress(bytes).hostAddress
        val prefix = parts[1].toInt()
        val first = bytes.copyOf()
        val last = bytes.copyOf()
        for (bit in prefix until bytes.size * BITS) {
            val i = bit / BITS
            val mask = (1 shl (BITS - 1 - bit % BITS))
            first[i] = (first[i].toInt() and mask.inv()).toByte()
            last[i] = (last[i].toInt() or mask).toByte()
        }
        val a = InetAddress.getByAddress(first).hostAddress
        val b = InetAddress.getByAddress(last).hostAddress
        return if (a == b) a else "$a ~ $b (${count(bytes.size * BITS - prefix)}개)"
    }

    /** 범위 안 주소 수 — 2의 [hostBits] 제곱. IPv4 는 세 자리마다 쉼표, 그보다 크면(IPv6) `2^n` 으로 */
    private fun count(hostBits: Int): String =
        if (hostBits <= MAX_PREFIX_V4) {
            "%,d".format(java.util.Locale.ROOT, 1L shl hostBits)
        } else {
            "2^$hostBits"
        }

    private const val BITS = 8

    private fun octets(vararg o: String) = o.all { it.toInt() <= MAX_OCTET }
}
