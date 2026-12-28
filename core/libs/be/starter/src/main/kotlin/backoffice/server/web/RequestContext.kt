package backoffice.server.web

import backoffice.server.auth.SessionInfo
import jakarta.servlet.http.HttpServletRequest

/**
 * 요청 하나의 상태 — 공통 라이브러리의 필터 · 처리기 · 감사 로그가 함께 쓴다.
 * 업무 코드는 직접 쓰지 않는다 (Business · Downloads 가 대신 쓴다).
 */
class RequestContext(
    val clientIp: String,
    val path: String,
    val method: String,
    val rawBody: ByteArray,
) {
    /** 세션 판정 — 쿠키가 없거나 모르는 번호면 NONE */
    sealed interface SessionState {
        data object None : SessionState

        data class Valid(
            val session: SessionInfo,
        ) : SessionState

        /** 끊긴 세션 — 사유 코드와(다른 곳 로그인이면) 새 로그인의 시각 · IP (docs/03. 로그인.md §6-20 · §6-29) */
        data class Ended(
            val idHash: ByteArray,
            val reason: String,
            val newAt: String?,
            val newIp: String?,
            val stale: Boolean,
        ) : SessionState
    }

    var session: SessionState = SessionState.None
    var api: BackofficeApi? = null

    /** 지금 살아 있는 등급 — 사번 · 부서 코드가 같을 때만 (docs/05. 계정 그룹.md §3-15). 로그인 전이면 null */
    var role: backoffice.server.auth.Role? = null
    var action: String = path

    /** 접속한 브라우저 · OS — User-Agent 에서 읽는다. 감사 로그의 client 에 남는다 (docs/09. 감사 로그/02. 레코드.md §1-13) */
    var browser: String? = null
    var os: String? = null
    var device: String? = null

    /** 감사 로그의 client — 접속 IP · 브라우저 · OS */
    fun client(): Map<String, String?> = linkedMapOf("ip" to clientIp, "browser" to browser, "os" to os, "device" to device)

    /** 감사 로그의 actor — 로그인한 요청은 계정 ID, 로그인 전 · 로그인 · 등록 · 재설정은 접속 IP (docs/09. 감사 로그/02. 레코드.md §1-2-1) */
    var actor: String = clientIp

    /** 처리기가 읽은 요청 DTO — 감사 로그는 이것의 `@Pii` 를 따라 가린다 */
    var requestBody: Any? = null

    /** 화면이 만들지 않는 요청의 종류 — 있으면 IP 자동 차단이 센다 (docs/01. 접근 통제.md §2-3-3) */
    var abnormal: String? = null
    var result: String? = null
    var account: Any? = null
    var download: Any? = null
    var piiView: Any? = null

    /** 같은 트랜잭션에 함께 남길 감사 줄 (예: 새 로그인이 이전 세션을 끊은 기록) */
    val extraRecords = mutableListOf<Map<String, Any?>>()

    /**
     * 실패여도 처리기 안의 변경을 되돌리지 않고 실패 기록과 함께 같은 트랜잭션으로 남긴다 — 로그인 실패 횟수처럼
     * 판정과 증가 사이에 다른 요청이 끼면 안 되는 것 (docs/04. 비밀번호.md §4-6, 쓰기는 BEGIN IMMEDIATE 로 한 줄로 선다)
     */
    var commitFailure = false

    /** 업무 트랜잭션을 되돌린 뒤 실패 기록과 함께 남길 변경 (예: 비밀번호 실패 횟수) — docs/09. 감사 로그/01. 요구사항.md §4-6 */
    val afterRollback = mutableListOf<() -> Unit>()

    /** 응답을 다 내보낸 뒤 할 일 (예: 내려받기 자리 반납) — 성공 · 실패와 관계없이 한 번만 돈다 */
    private val afterResponse = mutableListOf<() -> Unit>()

    fun afterResponse(work: () -> Unit) {
        synchronized(afterResponse) { afterResponse += work }
    }

    fun runAfterResponse() {
        val works = synchronized(afterResponse) { afterResponse.toList().also { afterResponse.clear() } }
        works.forEach { runCatching(it) }
    }

    /** 서비스 서버 서명을 확인한 요청인가 — [BackofficeApi.service] API 만 이것으로 들어온다 */
    var serviceCaller = false

    /** 응답이 원문 보기 1회 권한으로 나가는가 (docs/07. 개인정보 처리.md §4-7) */
    var reveal = false

    /** 트랜잭션 전에 끝내 둔 것 ([BeforeTx]) — 비밀번호 해시 판정 · 감사 체인 검증 결과 · 대시보드의 접속 통계 */
    var hashes: backoffice.server.auth.HashAhead.Done? = null
    var chainVerified: backoffice.server.audit.ChainChecks.VerifyResult? = null
    var loginCharts: backoffice.server.dashboard.DashboardController.LoginCharts? = null

    /** 내려받기 자리를 잡았는가 ([backoffice.server.attachment.DownloadSlots]) */
    var downloadSlot = false

    /** 기록을 남기지 못했을 때 화면에 보일 문구 — 다운로드는 따로 정해져 있다 (docs/07. 개인정보 처리.md §7-2) */
    var auditFailedMessage: String? = null

    /** 새로 발급한 세션 번호 — 응답에 쿠키로 싣는다 */
    var issuedSessionToken: String? = null
    var clearCookie = false

    val sessionInfo: SessionInfo? get() = (session as? SessionState.Valid)?.session

    companion object {
        private const val ATTR = "backoffice.RequestContext"

        fun of(req: HttpServletRequest): RequestContext = req.getAttribute(ATTR) as RequestContext? ?: error("공통 라이브러리 필터를 지나지 않은 요청이다")

        fun attach(
            req: HttpServletRequest,
            ctx: RequestContext,
        ) = req.setAttribute(ATTR, ctx)

        fun current(req: HttpServletRequest): RequestContext? = req.getAttribute(ATTR) as RequestContext?
    }
}
