package backoffice.server.service

import backoffice.crypto.CryptoAlgorithm
import backoffice.crypto.Digests
import backoffice.crypto.Hmac
import backoffice.crypto.KeyFiles
import backoffice.server.config.BackofficeProperties
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.math.abs

/**
 * 서비스 서버 간 API 인증 — 서비스 서버가 이용자 본인 확인을 끝낸 뒤 BO 를 부른다 (사용자 결정, 2026-12-07).
 * BO 세션이 아니라 공유 키(`keys/service-api-hmac-sha384.key`, purpose `service-api`, 384비트)의 HMAC-SHA384 서명으로 호출자를 확인한다.
 *
 * 서명 = hex(HMAC-SHA384(키, [payload])) — "v3\n" + 시각 + "\n" + [NONCE_HEADER] 값 + "\n" + 요청 경로 + "\n" + hex(SHA-384(본문 바이트)).
 * v3 은 2026-12-17 CNSA 2.0 에 맞춘 판이다 — v2(HMAC-SHA256 · SHA-256)는 받지 않는다.
 * 규격 원본 docs/24. 개인정보 유출 공지/02. 서비스 서버 API.md §2
 * 시각은 유닉스 초이고 서버 시계와 [WINDOW_SECONDS] 안이어야 한다.
 *
 * 키 파일이 없으면 기동은 하고 서명 API 만 거절한다 — 키를 아직 만들지 않은 서버가 멈추지 않게. 파일이 있는데 형식 · 권한이 틀리면 기동을 막는다.
 * 회원번호 조회값([memberIndex])도 이 키에서 나눈 키로 만든다 — 회원번호는 암호화해 두므로 찾을 때 쓸 값이 따로 필요하다.
 */
@Component
class ServiceAuth(
    props: BackofficeProperties,
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(ServiceAuth::class.java)
    private val mac: Hmac?
    private val indexMac: Hmac?

    init {
        val path = Path.of(props.keys.serviceApi)
        if (Files.exists(path)) {
            val f = KeyFiles.readSecret(path, KeyFiles.Purpose.SERVICE_API, needsKid = false, bytes = Hmac.keyBytes(CryptoAlgorithm.HMAC_SHA384))
            mac = Hmac(f, CryptoAlgorithm.HMAC_SHA384)
            indexMac = mac.derive(INDEX_LABEL)
            log.info("키 {} — {} (서비스 서버 간 API 서명 · 회원번호 조회값)", f.purpose.value, mac.describe())
        } else {
            mac = null
            indexMac = null
            log.warn("!!! 서비스 연동 키 없음 ({}) — /api/service/** 서명 API 를 모두 거절한다. 회원번호 조회값은 키를 둔 뒤 기동할 때 채운다", path)
        }
    }

    val enabled: Boolean get() = mac != null

    /** 서명이 맞고 시각이 창 안이면 true. 키가 없으면 늘 false. [nonce] 는 요청마다 새로 만든 값 — 서명에 들어간다 */
    fun verify(
        path: String,
        timestamp: String?,
        nonce: String?,
        signature: String?,
        body: ByteArray,
        now: Instant = Instant.now(),
    ): Boolean {
        val m = mac ?: return false
        val ts = timestamp?.takeIf { it.length <= MAX_TS_LENGTH }?.toLongOrNull()?.takeIf { abs(now.epochSecond - it) <= WINDOW_SECONDS } ?: return false
        val once = nonce?.takeIf { NONCE.matches(it) } ?: return false
        val given = signature?.lowercase()?.takeIf { it.length == SIGNATURE_HEX_LENGTH && it.all { c -> c in '0'..'9' || c in 'a'..'f' } } ?: return false
        val expected = m.macHex(payload(ts.toString(), once, path, body).toByteArray(Charsets.UTF_8))
        return Digests.equal(expected.toByteArray(Charsets.US_ASCII), given.toByteArray(Charsets.US_ASCII))
    }

    /**
     * 재전송 방지 — [verify] 를 통과한 요청의 1회용 값을 처음 받았으면 true. 시각 창(앞뒤 [WINDOW_SECONDS]) 동안 기억하므로
     * 가로챈 요청을 창 안에 다시 보내도 받지 않는다. 창이 지나면 [verify] 가 시각으로 거절한다.
     * 기억은 DB(`bo_service_nonce`)에 둔다 — 서버가 여러 대여도 같은 값을 두 번 받지 않고, 재기동해도 남는다 (2026-12-16 — 전: 서버 메모리).
     * 서명이 맞은 요청만 들어오므로 키를 가진 서비스 서버의 요청 수만큼만 쌓이고, 창이 지난 값은 받을 때마다 지운다
     */
    fun firstUse(
        nonce: String?,
        now: Instant = Instant.now(),
    ): Boolean {
        val key = nonce?.takeIf { NONCE.matches(it) } ?: return false
        val sec = now.epochSecond
        jdbc.sql("DELETE FROM bo_service_nonce WHERE expires_at < ?").param(sec).update()
        // 같은 값이 이미 있으면 넣지 않는다(0줄) — 여러 서버가 동시에 받아도 DB 의 기본키가 하나만 받는다
        return jdbc.sql("INSERT INTO bo_service_nonce (nonce, expires_at) VALUES (?, ?) ON CONFLICT(nonce) DO NOTHING").params(key, sec + 2 * WINDOW_SECONDS).update() == 1
    }

    /** 회원번호 조회값 — 앞뒤 공백을 지운 값으로 만든다. 키가 없으면 null */
    fun memberIndex(memberNo: String): String? = indexMac?.macHex(memberNo.trim().toByteArray(Charsets.UTF_8))

    companion object {
        const val TIMESTAMP_HEADER = "Service-Timestamp"
        const val SIGNATURE_HEADER = "Service-Signature"

        /** 요청마다 새로 만드는 1회용 값 — 영문 · 숫자 · `-` · `_` 16 ~ 64자(예: 난수 16바이트의 hex). 같은 값을 다시 쓰면 거절한다 */
        const val NONCE_HEADER = "Service-Nonce"
        private val NONCE = Regex("^[A-Za-z0-9_-]{16,64}$")
        const val WINDOW_SECONDS = 300L
        private const val MAX_TS_LENGTH = 12
        private const val SIGNATURE_HEX_LENGTH = 96
        private const val INDEX_LABEL = "backoffice/pii-breach/member-index/v2"

        /** 회원번호 조회값의 16진수 길이 — 이 길이가 아닌 값(옛 HMAC-SHA256, 64자)은 기동할 때 다시 계산한다 */
        const val INDEX_HEX_LENGTH = 96

        /** 서명할 글 — 서비스 서버도 같은 순서로 만든다 */
        fun payload(
            timestamp: String,
            nonce: String,
            path: String,
            body: ByteArray,
        ): String = "v3\n$timestamp\n$nonce\n$path\n" + Digests.sha384(body).toHexString()
    }
}
