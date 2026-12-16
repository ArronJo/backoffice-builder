package backoffice.server.web

import backoffice.server.access.IpAllowList
import backoffice.server.config.BackofficeProperties
import backoffice.server.system.LocationBlock
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.security.web.util.matcher.IpAddressMatcher
import org.springframework.stereotype.Component

/**
 * 접속 IP · IP 허용 목록 (docs/01. 접근 통제.md §1). IP · CIDR 판정은 spring-security-web 의 IpAddressMatcher 만 쓴다.
 * 허용 목록 자체(설정 파일 ∪ 화면에서 더한 것)는 [IpAllowList] 가 가진다.
 * 접속 IP 는 TCP 상대 주소다. 그 주소가 신뢰 프록시일 때만 `X-Forwarded-For` 를 오른쪽부터 읽어
 * 신뢰 프록시가 아닌 첫 주소를 쓴다 (§1-6).
 */
@Component
class ClientIp(
    props: BackofficeProperties,
    private val allowList: IpAllowList,
    private val location: LocationBlock,
) {
    private val log = LoggerFactory.getLogger(ClientIp::class.java)

    private val proxies =
        props.access.trustedProxies
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(::IpAddressMatcher)

    private val allowRaw = allowList.base.map { it.entry }
    private val proxyRaw =
        props.access.trustedProxies
            .map(String::trim)
            .filter(String::isNotEmpty)

    /**
     * 배포 구성이 접속 IP 를 무력하게 만드는지 기동 때 알린다 — 동작은 바꾸지 않는다 (docs/01. 접근 통제.md §1-6-1).
     * 1. 허용 목록에 루프백 밖 주소가 있는데 신뢰 프록시가 없다 — 화면 서버(Next)를 거친 요청은 모두 127.0.0.1 로 보여 허용 목록 · IP 별 요청 제한이 듣지 않는다
     * 2. 루프백(화면 서버)을 신뢰 프록시로 두었다 — Next 는 사용자가 보낸 X-Forwarded-For 를 그대로 넘긴다. 앞단 프록시가 실제 주소를 덧붙이지 않으면 위조된다
     */
    @EventListener(ApplicationReadyEvent::class)
    fun warnDeployment() {
        val outside = allowRaw.filterNot(::isLoopback)
        if (outside.isNotEmpty() && proxyRaw.isEmpty()) {
            log.warn(
                "!!! 접속 IP 경고 — 허용 목록에 {} 가 있지만 신뢰 프록시가 없다. 화면 서버를 거친 요청은 모두 127.0.0.1 로 보인다 " +
                    "(IP 허용 목록 · 요청 제한 · 감사 로그 접속 IP 무력). docs/01. 접근 통제.md §1-6-1",
                outside,
            )
        }
        if (proxyRaw.any(::isLoopback)) {
            log.warn(
                "!!! 접속 IP 경고 — 루프백({})을 신뢰 프록시로 두었다. 앞단 프록시가 실제 접속 주소를 X-Forwarded-For 에 덧붙이지 않으면 " +
                    "사용자가 보낸 값으로 IP 를 위조할 수 있다. docs/01. 접근 통제.md §1-6-1",
                proxyRaw.filter(::isLoopback),
            )
        }
    }

    private fun isLoopback(entry: String) = entry.startsWith("127.") || entry == "::1" || entry.startsWith("0:0:0:0:0:0:0:1") || entry == "localhost"

    fun resolve(req: HttpServletRequest): String {
        val remote = req.remoteAddr
        if (proxies.isEmpty() || !isProxy(remote)) return remote
        val chain =
            req
                .getHeaders("X-Forwarded-For")
                .toList()
                .flatMap { it.split(',') }
                .map(String::trim)
                .filter(String::isNotEmpty)
        for (ip in chain.asReversed()) if (!isProxy(ip)) return ip
        return chain.firstOrNull() ?: remote
    }

    /** 목록이 비어 있으면 모두 거절한다 (§1-4). 해외 IP 차단 · 위치 차단 목록에 걸리는 IP 도 거절한다 (§1-9 · §1-10) */
    fun allowed(ip: String): Boolean = allowList.allowed(ip) && !location.blocks(ip)

    private fun isProxy(ip: String) = proxies.any { runCatching { it.matches(ip) }.getOrDefault(false) }
}
