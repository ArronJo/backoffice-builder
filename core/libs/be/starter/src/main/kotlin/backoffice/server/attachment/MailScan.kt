package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.james.mime4j.MimeException
import org.apache.james.mime4j.codec.DecodeMonitor
import org.apache.james.mime4j.codec.DecoderUtil
import org.apache.james.mime4j.io.MaxNestingDepthLimitException
import org.apache.james.mime4j.io.MaxPartCountLimitException
import org.apache.james.mime4j.stream.EntityState
import org.apache.james.mime4j.stream.Field
import org.apache.james.mime4j.stream.MimeConfig
import org.apache.james.mime4j.stream.MimeTokenStream
import org.apache.james.mime4j.stream.RawFieldParser
import org.apache.james.mime4j.stream.RecursionMode
import org.apache.james.mime4j.util.MimeParameterMapping
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * 메일(eml) 첨부의 안 검사 (docs/21. 파일 저장.md §4-9-4) — Apache James Mime4j 로 구조만 따라가며 머리글만 읽는다.
 * 첨부 본문은 풀지 않는다. 첨부 · 본문 조각마다 이름(`filename` · `name`)에 압축과 같은 이름 규칙([ArchiveScan.name])을 건다.
 * 안을 볼 수 없게 감싼 조각(암호 · 서명 봉투, winmail.dat)과 너무 깊이 겹친 전달 메일은 거절한다.
 */
internal object MailScan {
    /** 첨부 · 본문 조각 수 상한 — 맨 위 메일은 세지 않는다 */
    const val MAX_PARTS = 100

    /** 조각이 겹치는 깊이 상한 — 맨 위 메일이 1 */
    const val MAX_NESTING = 10

    /** 메일 안의 메일(message/rfc822) 깊이 상한 — 맨 위 메일 + 전달 메일 두 겹 */
    const val MAX_MESSAGES = 3

    /** 안을 볼 수 없는 조각 형식(소문자) — 암호 · 서명 봉투, Outlook 의 winmail.dat */
    private val OPAQUE = setOf("multipart/encrypted", "application/pkcs7-mime", "application/x-pkcs7-mime", "application/ms-tnef", "application/vnd.ms-tnef")

    private val CONFIG =
        MimeConfig
            .custom()
            .setMaxLineLen(4_000)
            .setMaxHeaderCount(500)
            .setMaxHeaderLen(10_000)
            .setMaxTotalHeaderLen(1024L * 1024)
            .setMaxPartCount(MAX_PARTS)
            .setMaxNestingDepth(MAX_NESTING)
            .build()

    private const val WHERE = "메일"

    fun scan(raw: ByteArray) {
        try {
            val s = MimeTokenStream(CONFIG)
            s.setRecursionMode(RecursionMode.M_RECURSE)
            s.parse(ByteArrayInputStream(raw))
            var messages = 0
            var state = s.state
            while (state != EntityState.T_END_OF_STREAM) {
                when (state) {
                    EntityState.T_START_MESSAGE -> if (++messages > MAX_MESSAGES) throw tooDeep()
                    EntityState.T_END_MESSAGE -> messages--
                    EntityState.T_FIELD -> field(s.field)
                    else -> Unit
                }
                state = s.next()
            }
        } catch (_: MaxPartCountLimitException) {
            throw ApiException.invalid("메일 안의 첨부가 너무 많습니다. ${MAX_PARTS}개까지 올릴 수 있습니다.")
        } catch (_: MaxNestingDepthLimitException) {
            throw tooDeep()
        } catch (_: MimeException) {
            throw unreadable()
        } catch (_: IOException) {
            throw unreadable()
        }
    }

    /** Content-Type · Content-Disposition 의 이름 매개변수를 판정한다. RFC 2231(이어 쓰기 · 글자 인코딩) · RFC 2047 을 푼 이름과 날 이름을 둘 다 본다 */
    private fun field(f: Field) {
        val header = f.name.lowercase()
        if (header != "content-type" && header != "content-disposition") return
        val body = RawFieldParser.DEFAULT.parseRawBody(RawFieldParser.DEFAULT.parseField(f.raw))
        if (header == "content-type" && body.value.orEmpty().lowercase() in OPAQUE) {
            throw ApiException.invalid("암호화 · 서명으로 감싼 부분이 있는 메일은 올릴 수 없습니다. 안의 내용을 확인할 수 없습니다.")
        }
        val joined = MimeParameterMapping()
        for (p in body.params) {
            if (p.name.lowercase().substringBefore('*') !in NAME_PARAMS || p.value == null) continue
            joined.addParameter(p.name, p.value)
            check(p.value)
        }
        NAME_PARAMS.forEach { joined.get(it)?.let(::check) }
    }

    private fun check(name: String) = ArchiveScan.name(DecoderUtil.decodeEncodedWords(name, DecodeMonitor.SILENT), WHERE)

    private val NAME_PARAMS = listOf("filename", "name")

    private fun tooDeep() = ApiException.invalid("메일 안에 겹친 메일이 너무 깊어 올릴 수 없습니다.")

    private fun unreadable() = ApiException.invalid("메일 파일을 읽을 수 없습니다.")
}
