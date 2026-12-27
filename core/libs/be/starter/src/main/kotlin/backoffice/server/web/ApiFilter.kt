package backoffice.server.web

import backoffice.crypto.Digests
import backoffice.server.audit.Aggregates
import backoffice.server.audit.AuditWriter
import backoffice.server.auth.Sessions
import backoffice.server.config.BackofficeProperties
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingResponseWrapper
import tools.jackson.databind.node.ObjectNode
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * 모든 `/api/` 요청이 이 순서로 지난다 (docs/11. 문서화.md §2-1 의 API 요청 처리 흐름).
 * 1. IP 허용 목록 — 모든 처리보다 먼저 (docs/01. 접근 통제.md §1-2). 거절은 IP 마다 1분에 한 줄로 묶어 남긴다
 * 1-1. 차단 IP — 허용 목록 안이어도 거절한다. 같은 API 연타면 이 자리에서 막는다 (docs/01. 접근 통제.md §2)
 * 2. 요청 횟수 제한 — 로그인 전 IP 당, 로그인 후 계정 당 (docs/02. API 규칙.md §4). 거절은 업무 · 체인을 거치지 않는다
 * 3. 따옴표 없는 숫자 검사 — 받은 원문 단계에서 (§1-2)
 * 3-1. 같은 요청 거절 — 같은 세션(로그인 전은 IP) · 같은 API · 같은 본문이 100ms 안에 다시 오면 처음 것만 처리한다 (§4-4)
 * 4. 트랜잭션을 열고 처리기를 부른 뒤, 같은 트랜잭션에 감사 대기 줄을 넣는다 (docs/09. 감사 로그/01. 요구사항.md §4-2).
 *    실패면 되돌린 뒤 새 트랜잭션으로 실패 기록을 넣는다 (§4-6). 기록하지 못하면 결과를 돌려주지 않는다 (§4-1 · §4-3)
 * 응답은 기록이 끝날 때까지 버퍼에 두었다가 내보낸다.
 * 어떤 예외든 잡아 오류 응답으로 바꾼다 — 기록하지 못하면 처리하지 않는다 (fail-closed, §4-1).
 */
@Suppress("TooGenericExceptionCaught")
class ApiFilter(
    private val clientIp: ClientIp,
    private val sessions: Sessions,
    private val aggregates: Aggregates,
    private val writer: AuditWriter,
    private val catalog: ApiCatalog,
    private val props: BackofficeProperties,
    private val device: backoffice.server.account.DeviceInfo,
    txm: PlatformTransactionManager,
    private val guard: backoffice.server.access.IpBlockGuard,
    private val blocks: backoffice.server.notice.Blocks,
    private val service: backoffice.server.service.ServiceAuth,
    private val accounts: backoffice.server.account.Accounts,
    private val auth: org.springframework.beans.factory.ObjectProvider<AuthInterceptor>,
    private val attachments: org.springframework.beans.factory.ObjectProvider<backoffice.server.attachment.Attachments>,
    private val preparations: Preparations,
) : OncePerRequestFilter() {
    /** 세션 쿠키 이름 · Secure — 설정으로 나뉜다 (docs/03. 로그인.md §6-11-1) */
    private val cookieName = if (props.session.secureCookie) Sessions.COOKIE else Sessions.COOKIE_PLAIN
    private val cookieSecure = if (props.session.secureCookie) "Secure; " else ""
    private val log = LoggerFactory.getLogger(ApiFilter::class.java)
    private val tx = TransactionTemplate(txm)
    private val buckets = ConcurrentHashMap<String, Bucket>()

    /** 업로드 본문을 동시에 읽는 수 — 본문(최대 31MB)이 메모리에 오르는 동안 자리를 잡는다 */
    private val uploadSlots = UploadSlots()

    /** 같은 요청을 처음 받은 시각(nanoTime) — 키는 [duplicateKey] */
    private val recent = ConcurrentHashMap<String, Long>()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !canonicalPath(request).startsWith("/api/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        // 모든 /api/ 응답의 보안 머리글 — 처리기 전에 거절한 응답도 포함. BE 를 직접 여는 구성에서도 붙는다.
        // HSTS 는 HTTPS 를 맡는 앞단에 둔다 — 브라우저에 기억돼 되돌리기 어렵다 (모의해킹 6차 판단, 사용자 결정 2026-12-10)
        SECURITY_HEADERS.forEach(response::setHeader)
        val ctx = admit(request, response)?.takeUnless { badPath(request, response) || serviceBlocked(it, response) } ?: return
        val body = ctx.rawBody
        val path = ctx.path
        val wrapped = CachedBodyRequest(request, body)
        val buffered = ContentCachingResponseWrapper(response)
        try {
            handle(ctx, request, wrapped, buffered, chain)
        } finally {
            ctx.runAfterResponse()
        }
    }

    private fun handle(
        ctx: RequestContext,
        request: HttpServletRequest,
        wrapped: HttpServletRequest,
        buffered: ContentCachingResponseWrapper,
        chain: FilterChain,
    ) {
        val body = ctx.rawBody
        val path = ctx.path

        // 세션 상태 확인 — 아무것도 바꾸지 않는다. 감사 로그는 세션마다 1시간 단위로 묶는다 (docs/09. 감사 로그/01. 요구사항.md §4-19)
        if (path == STATUS_PATH) {
            ctx.sessionInfo?.let { aggregates.sessionStatus(it.idHash.toHexString(), it.loginId) }
            chain.doFilter(wrapped, buffered)
            finish(ctx, buffered)
            return
        }
        if (request.method != "POST") {
            ctx.action = path
            // 응답을 내보내기 전에 센다 — 다음 요청이 차단을 보게 (docs/01. 접근 통제.md §2-3)
            guard.abnormal(ctx.clientIp, "METHOD")
            reject(ctx, buffered, 405, "METHOD", "POST 로만 부를 수 있습니다.", "INVALID")
            return
        }
        catalog.find(path)?.let { ctx.action = it.action }
        if (RawJson.hasBareNumber(body)) {
            guard.abnormal(ctx.clientIp, "NUMBER")
            reject(ctx, buffered, 400, "NUMBER_NOT_STRING", "숫자는 따옴표로 감싼 문자열로 보내야 합니다.", "REJECTED_NUMBER_NOT_STRING")
            return
        }
        if (!isUpload(request) && duplicate(ctx)) {
            reject(ctx, buffered, 409, "DUPLICATE_REQUEST", "같은 요청이 방금 들어와 한 번만 처리했습니다.", "REJECTED_DUPLICATE")
            return
        }

        // 업로드 본문은 트랜잭션 밖에서 읽는다 — 안에서 읽으면 느리게 보내는 동안 DB 연결과 쓰기 잠금을 잡고 있다
        val upload = isUpload(request)
        // 한 계정은 업로드 본문을 하나씩만 읽는다 — 천천히 보내는 한 사람이 서버의 업로드 자리를 모두 잡지 못하게 (보안 스캔, 2026-12-11)
        val who = ctx.actor
        val slot = if (upload) uploadSlots.take(who) else null
        if (upload && slot == null) {
            reject(ctx, buffered, 503, "UPLOAD_BUSY", "파일 처리가 많습니다. 잠시 뒤 다시 시도하세요.", "INVALID")
            return
        }
        try {
            if (upload) readParts(ctx, request)
            // 느린 계산은 쓰기 잠금을 잡기 전에 끝낸다
            val refusal = if (upload) null else preparations.run(ctx, request)
            if (refusal == null) {
                process(ctx, wrapped, buffered, chain)
            } else {
                reject(ctx, buffered, refusal.status, refusal.code, refusal.message, refusal.result)
            }
        } finally {
            slot?.give()
        }
    }

    /**
     * multipart 본문을 읽어 둔다. 실패(크기 초과 등)는 서블릿 컨테이너가 기억했다가 처리기가 부를 때 다시 던진다 — 그 응답은 ErrorAdvice 가 쓴다.
     * 첨부 업로드는 내용 검사 · 악성코드 검사도 여기서(트랜잭션 밖) 먼저 한다 — 안에서 하면 해석하는 동안 DB 쓰기 잠금(BEGIN IMMEDIATE)을 쥐어
     * 다른 사람의 쓰기(로그인 포함)가 기다리다 실패한다 (docs/21. 파일 저장.md §5-13). 인터셉터가 통과시킬 요청만 검사한다
     */
    private fun readParts(
        ctx: RequestContext,
        request: HttpServletRequest,
    ) {
        try {
            request.parts
        } catch (e: Exception) {
            log.debug("업로드 본문을 읽지 못했다 — 처리기에서 다시 알린다", e)
            return
        }
        if (!ATTACHMENT_UPLOAD.matches(ctx.path)) return
        val entry = catalog.find(ctx.path) ?: return
        val files = attachments.ifAvailable ?: return
        try {
            if (auth.getObject().admits(entry, ctx, request)) files.prepare(request)
        } catch (e: Exception) {
            // 결과가 없으면 저장(save)이 503 으로 거절한다 — 감사 기록은 process 가 남긴다
            log.error("첨부 사전 검사 실패 — API={}", ctx.action, e)
        }
    }

    /** 4 단계 — 트랜잭션 안에서 처리기를 부르고 감사 기록을 남긴 뒤 응답을 내보낸다 */
    private fun process(
        ctx: RequestContext,
        wrapped: HttpServletRequest,
        buffered: ContentCachingResponseWrapper,
        chain: FilterChain,
    ) {
        var result = "ERROR"
        var failureCommitted = false
        try {
            tx.executeWithoutResult { status ->
                (ctx.session as? RequestContext.SessionState.Ended)?.let(sessions::expire)
                ctx.sessionInfo?.let { sessions.touch(it.idHash) }
                chain.doFilter(wrapped, buffered)
                result = ctx.result ?: resultOf(buffered.status)
                if (result == SUCCESS) {
                    writer.write(record(ctx, result))
                    ctx.extraRecords.forEach(writer::write)
                } else if (ctx.commitFailure) {
                    // 판정과 실패 횟수 증가를 한 트랜잭션에 — 되돌린 뒤 따로 올리면 그 사이에 다른 요청이 옛 횟수를 읽는다.
                    // 이 실패로 계정이 잠겼으면 잠금 기록(ACCOUNT_LOCK)이 extraRecords 에 있다 (docs/09. 감사 로그/02. 레코드.md §2-26)
                    writer.write(record(ctx, result))
                    ctx.extraRecords.forEach(writer::write)
                    failureCommitted = true
                } else {
                    status.setRollbackOnly()
                }
            }
        } catch (e: Exception) {
            log.error("요청 처리 실패 — API={}", ctx.action, e)
            result = "ERROR"
            ctx.issuedSessionToken = null
            buffered.resetBuffer()
            writeJson(buffered, 500, "ERROR", ctx.auditFailedMessage ?: "처리 중 오류가 발생했습니다.")
        }
        if (result != SUCCESS && !failureCommitted) {
            try {
                tx.executeWithoutResult {
                    (ctx.session as? RequestContext.SessionState.Ended)?.let(sessions::expire)
                    ctx.sessionInfo?.let { sessions.touch(it.idHash) }
                    ctx.afterRollback.forEach { it() }
                    writer.write(record(ctx, result))
                }
            } catch (e: Exception) {
                // 실패 기록도 남기지 못했다 — 업무 변경은 이미 되돌려졌다 (§4-7)
                log.error("실패 기록을 남기지 못했다 — API={}", ctx.action, e)
                ctx.issuedSessionToken = null
                buffered.resetBuffer()
                writeJson(buffered, 500, "AUDIT_FAILED", ctx.auditFailedMessage ?: "기록을 남기지 못해 처리하지 않았습니다. 잠시 뒤 다시 시도하세요.")
            }
        }
        count(ctx, result)
        finish(ctx, buffered)
    }

    /** 1 · 2 단계 — IP 허용 목록 · 크기 · 요청 횟수. 거절하면 응답을 쓰고 null */
    private fun admit(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): RequestContext? {
        val ip = clientIp.resolve(request)
        if (outside(ip, request, response)) return null
        // 파일 업로드만 본문을 여기서 읽지 않는다 — 크기는 multipart 상한이 막는다 (docs/21. 파일 저장.md §5-8)
        val body = if (isUpload(request)) ByteArray(0) else request.inputStream.readNBytes(MAX_BODY + 1)
        if (body.size > MAX_BODY) {
            error(response, 413, "TOO_LARGE", "요청이 너무 큽니다.")
            return null
        }
        val ctx = RequestContext(ip, request.requestURI, request.method, body)
        device.parse(device.userAgent(request))?.let {
            ctx.browser = it.browser
            ctx.os = it.os
            ctx.device = it.device
        }
        RequestContext.attach(request, ctx)
        val cookie = request.cookies?.firstOrNull { it.name == cookieName }?.value
        // 서비스 서버 간 API 는 BO 세션을 보지 않는다 — 쿠키가 실려 와도 서명으로만 인증한다 ([backoffice.server.service.ServiceAuth])
        val serviceApi = catalog.find(ctx.path)?.api?.service == true
        ctx.session = if (serviceApi) RequestContext.SessionState.None else sessions.resolve(cookie)
        val valid = ctx.sessionInfo
        ctx.actor = valid?.loginId ?: ip
        // 이번 요청으로 연타가 찬 IP (docs/01. 접근 통제.md §2)
        val denied =
            when {
                // 서비스 서버는 이용자 여럿의 요청을 한 IP 로 모아 보낸다 — 연타 집계에 넣으면 조회가 몰릴 때 서비스 서버가 차단된다. 서명 실패만 센다
                !serviceApi &&
                    guard.request(
                        ip,
                        valid?.idHash?.toHexString() ?: "ip:${backoffice.server.access.IpPrefix.key(ip)}",
                        catalog.find(ctx.path)?.action,
                        ctx.path,
                    ) -> {
                    blocked(ip, request, response).let { true }
                }

                serviceApi -> {
                    !serviceSigned(ctx, request, body, response)
                }

                else -> {
                    false
                }
            }
        if (denied) return null
        // 서비스 서버는 이용자 여럿의 요청을 한 IP 로 모아 보낸다 — 로그인 후 한도를 쓴다
        val (key, perMinute) =
            when {
                ctx.serviceCaller -> "svc:$ip" to props.rate.afterLoginPerMinute
                valid != null -> "acct:${valid.loginId}" to props.rate.afterLoginPerMinute
                else -> "ip:${backoffice.server.access.IpPrefix.key(ip)}" to props.rate.beforeLoginPerMinute
            }
        if (!bucket(key, perMinute).tryConsume(1)) {
            aggregates.rateLimited(ctx.actor, request.method)
            if (!ctx.serviceCaller) guard.rateLimited(ip)
            error(response, 429, "RATE_LIMITED", "요청이 너무 많습니다. 잠시 뒤 다시 시도하세요.")
            return null
        }
        // 업로드는 본문을 읽기 전에 등급까지 본다 — 넘기면 등급 확인(인터셉터)보다 먼저 파일(최대 31MB)이 메모리에 올라간다.
        // 요청 횟수 제한 뒤에 둔다 — 앞에 두면 이 거절은 횟수에 세지 않아 막힘 없이 보낼 수 있다
        return ctx.takeUnless { isUpload(request) && !uploadAllowed(ctx, response) }
    }

    /**
     * 업로드를 받아도 되는가 — 아는 API · 살아 있는 세션 · 그 API 의 등급. 아니면 감사 기록을 남기고 응답을 쓴 뒤 false.
     * 결재 · 비밀번호 변경 같은 나머지 판정은 인터셉터가 그대로 한다
     */
    private fun uploadAllowed(
        ctx: RequestContext,
        response: HttpServletResponse,
    ): Boolean {
        // 본문을 읽기 전에 거절한 업로드도 다른 거절처럼 감사 기록에 남긴다 (보안 점검 2026-12-22)
        fun refuse(
            status: Int,
            code: String,
            message: String,
        ) = reject(ctx, ContentCachingResponseWrapper(response), status, code, message, resultOf(status))

        val entry = catalog.find(ctx.path)
        entry?.let { ctx.action = it.action }
        val api = entry?.api
        if (api == null) {
            guard.abnormal(ctx.clientIp, "NO_API")
            refuse(404, "NOT_FOUND", "없는 API 입니다.")
            return false
        }
        val s =
            when (val st = ctx.session) {
                is RequestContext.SessionState.Valid -> {
                    st.session
                }

                is RequestContext.SessionState.Ended -> {
                    refuse(
                        401,
                        "SESSION_ENDED",
                        backoffice.server.auth.AuthController
                            .ended(st)
                            .message,
                    )
                    return false
                }

                RequestContext.SessionState.None -> {
                    refuse(401, "LOGIN_REQUIRED", "로그인하세요.")
                    return false
                }
            }
        val role =
            if (s.isAd) {
                backoffice.server.auth.Role.USER
            } else {
                accounts.find(s.loginId)?.takeIf { it.lockedReason == null && it.roleValid }?.role
            }
        if (role == null || api.minRole.none { it.allows(role) }) {
            if (role != null) guard.abnormal(ctx.clientIp, "ROLE")
            refuse(403, "DENIED", "권한이 없습니다.")
            return false
        }
        return true
    }

    /** 서비스 서버 서명 확인 — 맞으면 이 요청을 서비스 서버 요청으로 표시한다. 틀리면 401 을 쓰고 IP 자동 차단에 센다 */
    private fun serviceSigned(
        ctx: RequestContext,
        request: HttpServletRequest,
        body: ByteArray,
        response: HttpServletResponse,
    ): Boolean {
        val nonce = request.getHeader(SERVICE_NONCE)
        if (!service.verify(ctx.path, request.getHeader(SERVICE_TS), nonce, request.getHeader(SERVICE_SIG), body)) {
            guard.abnormal(ctx.clientIp, "SERVICE_AUTH")
            error(response, 401, "SERVICE_AUTH", "서비스 서버 서명이 올바르지 않습니다.")
            return false
        }
        // 이미 받은 요청을 다시 보냈다(재전송) — 거절하되 자동 차단에는 세지 않는다(서비스 서버의 재시도 실수로 서비스가 막히지 않게)
        if (!service.firstUse(nonce)) {
            error(response, 409, "SERVICE_REPLAY", "이미 받은 요청입니다. 1회용 값을 새로 만들어 다시 서명하세요.")
            return false
        }
        ctx.serviceCaller = true
        ctx.actor = SERVICE_ACTOR
        return true
    }

    /**
     * 받지 않는 곳에서 온 요청 — 허용 목록 밖 IP, 차단 IP, 그리고 다른 사이트가 브라우저에게 시킨 요청(<img> · 자동 제출 폼 · 다른 출처의 fetch).
     * 다른 사이트의 요청은 **자동 차단에 세지 않는다** — 세면 메일 · 게시글에 넣은 그림 주소 몇 개로 남의 IP 를 차단시킬 수 있다. @return 거절했으면 true
     */
    private fun outside(
        ip: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Boolean {
        if (!clientIp.allowed(ip)) {
            aggregates.ipDenied(ip, request.method)
            error(response, 403, "IP_DENIED", "허용되지 않은 접속 위치입니다.")
            return true
        }
        if (crossSite(request)) {
            error(response, 403, "CROSS_SITE", "다른 사이트에서 보낸 요청은 받지 않습니다.")
            return true
        }
        // 차단 IP 도 여기서 — 본문(최대 1MB)을 읽기 전에 거절한다 (docs/01. 접근 통제.md §2)
        if (guard.isBlocked(ip)) {
            blocked(ip, request, response)
            return true
        }
        return false
    }

    /** 브라우저가 붙이는 Sec-Fetch-Site 가 same-origin · none(주소창) 이 아니면 다른 사이트에서 온 요청이다. 머리글이 없으면(서버 간 · 옛 브라우저) 넘긴다 */
    private fun crossSite(request: HttpServletRequest): Boolean = request.getHeader("Sec-Fetch-Site")?.lowercase()?.let { it != "same-origin" && it != "none" } == true

    /**
     * 변형 주소 거절 — `/api/service;x/a` · `/api/%73ervice/a` · `/api//service/a` 는 처리기에는 같은 API 로 닿지만 글자는 다르다.
     * 경로로 판정하는 규칙(서비스 차단 등)을 비켜 가지 못하게 정규 주소만 받는다
     */
    private fun badPath(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): Boolean {
        if (request.requestURI == request.contextPath + canonicalPath(request)) return false
        error(response, 400, "INVALID_PATH", "요청 주소가 올바르지 않습니다.")
        return true
    }

    /** 서비스 차단 — 세션 · 업무 처리 전에 끊는다. BO API 는 이 경로가 아니라 막히지 않는다 (docs/22. 공지사항.md §5) */
    private fun serviceBlocked(
        ctx: RequestContext,
        response: HttpServletResponse,
    ): Boolean {
        if (!backoffice.server.notice.Blocks
                .isServiceApi(ctx.path)
        ) {
            return false
        }
        val s = blocks.service() ?: return false
        writeBlocked(response, s)
        return true
    }

    private fun isUpload(request: HttpServletRequest) =
        request.method == "POST" && UPLOAD_PATH.matches(request.requestURI) && request.contentType?.lowercase()?.startsWith("multipart/form-data") == true

    /** 차단 IP 거절 — 화면은 `IP_BLOCKED` 를 받으면 차단 안내 화면으로 간다 (docs/01. 접근 통제.md §2-5) */
    private fun blocked(
        ip: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): RequestContext? {
        aggregates.ipBlocked(ip, request.method)
        error(response, 403, "IP_BLOCKED", BLOCKED_MESSAGE)
        return null
    }

    /** 처리 뒤, 응답을 내보내기 전 — 로그인 실패 · 화면이 만들지 않는 요청을 IP 자동 차단에 센다 (docs/01. 접근 통제.md §2-3) */
    private fun count(
        ctx: RequestContext,
        result: String,
    ) {
        if (ctx.path == LOGIN_PATH && result == "LOGIN_FAILED") guard.loginFailed(ctx.clientIp)
        ctx.abnormal?.let { guard.abnormal(ctx.clientIp, it) }
    }

    /**
     * 같은 요청이 [DUPLICATE_WINDOW_NANOS] 안에 다시 왔는가 (docs/02. API 규칙.md §4-4).
     * 처음 받은 시각부터 센다 — 두 번째는 처리기에 가지 않는다. 기억은 이 서버 메모리에만 있다(서버가 여럿이면 서버마다 따로 센다).
     */
    private fun duplicate(ctx: RequestContext): Boolean {
        if (ctx.path in DUPLICATE_EXEMPT) return false
        val key = duplicateKey(ctx)
        val now = System.nanoTime()
        if (recent.size > MAX_RECENT) recent.entries.removeIf { now - it.value >= DUPLICATE_WINDOW_NANOS }
        var dup = false
        recent.compute(key) { _, first ->
            if (first != null && now - first < DUPLICATE_WINDOW_NANOS) {
                dup = true
                first
            } else {
                now
            }
        }
        return dup
    }

    /** 세션(로그인 전은 IP) · API · 본문의 SHA-384. 비밀번호 봉투(`sealed`)는 보낼 때마다 암호문이 달라 비교에서 뺀다 */
    private fun duplicateKey(ctx: RequestContext): String {
        val who = ctx.sessionInfo?.idHash?.toHexString() ?: "ip:${ctx.clientIp}"
        val tree = RawJson.tree(ctx.rawBody)
        (tree as? ObjectNode)?.remove("sealed")
        val body = tree?.toString()?.toByteArray(Charsets.UTF_8) ?: ctx.rawBody
        return "$who ${ctx.path} ${Digests.sha384(body).toHexString()}"
    }

    /** 처리기에 가기 전에 거절한 요청도 남긴다 (docs/09. 감사 로그/01. 요구사항.md §2-8) */
    private fun reject(
        ctx: RequestContext,
        buffered: ContentCachingResponseWrapper,
        status: Int,
        code: String,
        message: String,
        result: String,
    ) {
        try {
            tx.executeWithoutResult { writer.write(record(ctx, result)) }
            writeJson(buffered, status, code, message)
        } catch (e: Exception) {
            log.error("거절 기록을 남기지 못했다 — API={}", ctx.action, e)
            writeJson(buffered, 500, "AUDIT_FAILED", "기록을 남기지 못해 처리하지 않았습니다. 잠시 뒤 다시 시도하세요.")
        }
        finish(ctx, buffered)
    }

    private fun record(
        ctx: RequestContext,
        result: String,
    ): Map<String, Any?> =
        writer.record(
            ctx.action,
            ctx.actor,
            ctx.method,
            requestFor(ctx, result),
            result,
            AuditWriter.Extra(ctx.account, ctx.download, ctx.piiView, ctx.client()),
        )

    /**
     * 감사 기록의 본문. 로그인하지 않은 요청은 크기를 묶는다 — 처리기가 읽은 DTO 는 RawAudit 의 상한을 지나지 않으므로 여기서 묶는다.
     * 로그인이 필요한 API 를 로그인 없이 부른 거절(DENIED)은 내용 없이 크기 · 해시만 (보안 스캔, 2026-12-11).
     * 로그인한 요청 · 서비스 서버 요청의 본문은 여기서 빼지 않는다 — 레코드 한 줄의 크기는 [AuditWriter.write] 가 묶는다 (보안 스캔, 2026-12-17)
     */
    private fun requestFor(
        ctx: RequestContext,
        result: String,
    ): Any? {
        val body = ctx.requestBody ?: RawAudit.of(ctx.rawBody, RawAudit.piiFields(catalog.find(ctx.path)?.handler))
        if (ctx.sessionInfo != null || ctx.serviceCaller) return body
        return writer.bounded(body, RawAudit.MAX_BYTES, contentless = result == "DENIED" && ctx.api?.public != true)
    }

    /** 쿠키 · 남은 초 헤더를 붙이고 버퍼를 내보낸다 (docs/03. 로그인.md §6-7 · §6-10 · §6-24) */
    private fun finish(
        ctx: RequestContext,
        buffered: ContentCachingResponseWrapper,
    ) {
        val token = ctx.issuedSessionToken
        if (token != null) {
            buffered.addHeader("Set-Cookie", "$cookieName=$token; ${cookieSecure}HttpOnly; SameSite=Strict; Path=/")
        }
        val ended = ctx.session is RequestContext.SessionState.Ended && ctx.api?.public != true
        if (ctx.clearCookie || ended) {
            buffered.addHeader("Set-Cookie", "$cookieName=; Max-Age=0; ${cookieSecure}HttpOnly; SameSite=Strict; Path=/")
        }
        if (ctx.clearCookie) buffered.setHeader("Clear-Site-Data", "\"cache\", \"cookies\", \"storage\"")
        val hash = token?.let(sessions::hash) ?: ctx.sessionInfo?.idHash
        val remaining = if (ctx.clearCookie) null else hash?.let { sessions.remaining(it) }
        buffered.setHeader(SESSION_HEADER, (remaining?.first ?: 0L).toString())
        buffered.setHeader("Cache-Control", "no-store")
        try {
            buffered.copyBodyToResponse()
        } finally {
            ctx.runAfterResponse()
        }
    }

    private fun bucket(
        key: String,
        perMinute: Long,
    ): Bucket {
        if (buckets.size > MAX_BUCKETS) buckets.clear()
        return buckets.computeIfAbsent(key) {
            Bucket
                .builder()
                .addLimit(
                    Bandwidth
                        .builder()
                        .capacity(perMinute)
                        .refillGreedy(perMinute, Duration.ofMinutes(1))
                        .build(),
                ).build()
        }
    }

    private fun resultOf(status: Int): String =
        when {
            status < 400 -> SUCCESS
            status == 401 || status == 403 -> "DENIED"
            status < 500 -> "INVALID"
            else -> "ERROR"
        }

    private fun error(
        response: HttpServletResponse,
        status: Int,
        code: String,
        message: String,
    ) = writeJson(response, status, code, message)

    /** 바디를 미리 읽어 둔 요청 — 처리기가 다시 읽을 수 있게 */
    private class CachedBodyRequest(
        request: HttpServletRequest,
        private val body: ByteArray,
    ) : HttpServletRequestWrapper(request) {
        override fun getInputStream(): ServletInputStream {
            val input = ByteArrayInputStream(body)
            return object : ServletInputStream() {
                override fun read(): Int = input.read()

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = input.read(b, off, len)

                override fun isFinished() = input.available() == 0

                override fun isReady() = true

                override fun setReadListener(listener: ReadListener?) = throw UnsupportedOperationException()
            }
        }

        override fun getReader() = BufferedReader(InputStreamReader(getInputStream(), Charsets.UTF_8))
    }

    companion object {
        const val SUCCESS = "SUCCESS"
        const val STATUS_PATH = "/api/session/status"

        /** 서비스 서버 간 API 의 감사 로그 actor */
        const val SERVICE_ACTOR = "service-api"
        private const val SERVICE_TS = backoffice.server.service.ServiceAuth.TIMESTAMP_HEADER
        private const val SERVICE_SIG = backoffice.server.service.ServiceAuth.SIGNATURE_HEADER
        private const val SERVICE_NONCE = backoffice.server.service.ServiceAuth.NONCE_HEADER
        private const val LOGIN_PATH = "/api/auth/login"

        private val SECURITY_HEADERS =
            linkedMapOf(
                "Cache-Control" to "no-store",
                "X-Content-Type-Options" to "nosniff",
                "X-Frame-Options" to "DENY",
                "Content-Security-Policy" to "default-src 'none'; frame-ancestors 'none'",
                "Referrer-Policy" to "no-referrer",
            )

        /** 차단 IP 안내 — 화면 · API 가 같은 문구 (docs/01. 접근 통제.md §2-5) */
        const val BLOCKED_MESSAGE = "이 위치(IP)의 접속이 차단되었습니다. 관리자에게 문의하세요."

        /** 세션이 끊기기까지 남은 초 (docs/03. 로그인.md §6-7) */
        const val SESSION_HEADER = "Session-Expires-In"

        // 첨부 업로드 · IP 위치 DB 조각 (docs/06. 사용자 관리.md §4-7-1)
        private val ATTACHMENT_UPLOAD = Regex("^/api/[a-z][a-z0-9-]{1,29}/attachment/upload$")
        private val UPLOAD_PATH = Regex("^/api/([a-z][a-z0-9-]{1,29}/attachment/upload|ip-geo/load/chunk)$")
        private const val MAX_BODY = 1024 * 1024
        private const val MAX_BUCKETS = 100_000

        /** 같은 요청으로 보는 간격 — 100ms (docs/02. API 규칙.md §4-4) */
        const val DUPLICATE_WINDOW_NANOS = 100_000_000L

        /** 부를 때마다 새 값을 주는 API — 같은 요청으로 거절하지 않는다 */
        private val DUPLICATE_EXEMPT = setOf("/api/auth/nonce", "/api/health")
        private const val MAX_RECENT = 10_000

        /** 서블릿 컨테이너가 해석을 마친 경로 — 인코딩 · 경로 매개변수 · 겹친 슬래시가 풀린 값 */
        private fun canonicalPath(request: HttpServletRequest) = request.servletPath.orEmpty() + request.pathInfo.orEmpty()

        private val blockedJson =
            tools.jackson.databind.json.JsonMapper
                .builder()
                .build()

        private fun writeBlocked(
            response: HttpServletResponse,
            s: backoffice.server.notice.Blocks.State,
        ) {
            response.status = 503
            response.contentType = "application/json;charset=UTF-8"
            response.setHeader("Cache-Control", "no-store")
            response.outputStream.write(blockedJson.writeValueAsBytes(linkedMapOf("code" to "SERVICE_BLOCKED", "title" to s.title, "message" to s.message, "content" to s.content)))
        }

        fun writeJson(
            response: HttpServletResponse,
            status: Int,
            code: String,
            message: String,
        ) {
            response.status = status
            response.contentType = "application/json;charset=UTF-8"
            val esc = message.replace("\\", "\\\\").replace("\"", "\\\"")
            response.outputStream.write("""{"code":"$code","message":"$esc"}""".toByteArray(Charsets.UTF_8))
        }
    }
}
