package backoffice.server.auth

import backoffice.crypto.KeyExchange
import backoffice.crypto.Randoms
import backoffice.server.config.BackofficeProperties
import backoffice.server.db.DbTime
import backoffice.server.web.ApiException
import backoffice.server.web.RequestContext
import backoffice.server.web.Sealed
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import tools.jackson.databind.json.JsonMapper

/**
 * 1회용 번호 · 봉투 열기 — docs/03. 로그인.md §5.
 * 번호는 32바이트 난수(base64url 43자)이고 DB 시각 + 유효 시간(기본 1분)과 함께 적는다 (§5-4 · §5-8 · §5-12 · §5-13).
 * 확인은 SQL 한 문장 — 지워진 행이 1개면 통과 (§5-6). 같은 암호문이 두 번 와도 하나만 통과한다.
 */
@Component
class Envelopes(
    private val jdbc: JdbcClient,
    private val kx: KeyExchange,
    private val props: BackofficeProperties,
) {
    private val json = JsonMapper.builder().build()

    /** 화면에 1회용 번호와 캡슐화 키를 함께 내려준다 (§5-11) */
    data class Nonce(
        val nonce: String,
        val encapsulationKey: String,
        val expiresIn: Int,
    )

    fun issue(): Nonce {
        val (text, raw) = Randoms.token()
        jdbc
            .sql("INSERT INTO bo_login_nonce (nonce, expires_at) VALUES (?, ${DbTime.plusSeconds(props.login.nonceSeconds.toLong())})")
            .param(raw)
            .update()
        return Nonce(text, kx.encapsulationKey, props.login.nonceSeconds)
    }

    /**
     * 봉투를 열고 안의 1회용 번호를 확인 · 삭제한다. [aad] 는 API 경로 — 다른 API 로 옮긴 봉투는 열리지 않는다.
     * @return 봉투 안의 값들 (예: password)
     */
    fun open(
        sealed: Sealed?,
        aad: String,
    ): Map<String, String> {
        val (values, nonce) = read(sealed, aad)
        val used = jdbc.sql("DELETE FROM bo_login_nonce WHERE nonce = ? AND expires_at > ${DbTime.NOW}").param(nonce).update()
        if (used != 1) throw ApiException(400, "NONCE", "요청이 만료되었습니다. 다시 시도하세요.", REJECTED_NONCE)
        // 요청이 실패해 되돌려져도 번호는 지운다 — 되살아나면 같은 봉투를 유효 시간 안에 다시 쓸 수 있다
        currentContext()?.afterRollback?.add { jdbc.sql("DELETE FROM bo_login_nonce WHERE nonce = ?").param(nonce).update() }
        return values - "nonce"
    }

    /** 번호를 쓰지 않고 안을 본다 — 트랜잭션 전에 비밀번호 해시를 계산할 때만. 열 수 없거나 번호가 살아 있지 않으면 null ([open] 이 거절한다) */
    fun peek(
        sealed: Sealed,
        aad: String,
    ): Map<String, String>? {
        val (values, nonce) = runCatching { read(sealed, aad) }.getOrNull() ?: return null
        val alive =
            jdbc
                .sql("SELECT COUNT(*) FROM bo_login_nonce WHERE nonce = ? AND expires_at > ${DbTime.NOW}")
                .param(nonce)
                .query(Int::class.java)
                .single()
        return if (alive == 1) values - "nonce" else null
    }

    /** 봉투를 풀어 값들과 1회용 번호를 읽는다 */
    private fun read(
        sealed: Sealed?,
        aad: String,
    ): Pair<Map<String, String>, ByteArray> {
        if (sealed == null) throw ApiException.invalid("요청이 올바르지 않습니다.")
        val plain =
            runCatching { kx.open(sealed.kem, sealed.iv, sealed.data, aad) }
                .getOrElse { throw ApiException(400, "ENVELOPE", "요청을 확인할 수 없습니다. 다시 시도하세요.", REJECTED_ENVELOPE) }
        val node = runCatching { json.readTree(plain) }.getOrNull()
        // 평문은 글자 값만 든 객체여야 한다 — 객체 · 배열 · 숫자가 든 평문은 화면이 만들지 않는다(봉투 오류로 거절한다)
        if (node == null || !node.isObject || node.properties().any { (_, v) -> !v.isString }) throw ApiException(400, "ENVELOPE", "요청을 확인할 수 없습니다. 다시 시도하세요.", REJECTED_ENVELOPE)
        val values = node.properties().associate { (k, v) -> k to v.stringValue() }
        val nonce = values["nonce"]?.let(Randoms::decodeToken) ?: throw ApiException(400, "NONCE", "요청이 만료되었습니다. 다시 시도하세요.", REJECTED_NONCE)
        return values to nonce
    }

    private fun currentContext(): RequestContext? = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request?.let(RequestContext::current)

    /** 만료된 번호 정리 — @return 지운 건수 (§5-7) */
    fun purgeExpired(): Int = jdbc.sql("DELETE FROM bo_login_nonce WHERE expires_at <= ${DbTime.NOW}").update()

    companion object {
        /** 감사 결과 — 봉투를 열 수 없다(깨짐 · 다른 API 로 옮김 · 다른 키) (docs/09. 감사 로그/02. 레코드.md §5-11) */
        const val REJECTED_ENVELOPE = "REJECTED_ENVELOPE"

        /** 감사 결과 — 1회용 번호가 없다 · 만료됐다 · 이미 썼다(재전송) (§5-12) */
        const val REJECTED_NONCE = "REJECTED_NONCE"
    }
}
