package backoffice.server

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KEM
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 시험용 브라우저 — 화면(@backoffice/fe)과 같은 방식으로 부른다: 1회용 번호를 받아 ML-KEM-1024 봉투로 비밀번호를 보내고(docs/03. 로그인.md §5),
 * 세션 쿠키(`__Host-sid`, Secure 를 끈 구성이면 `sid` — docs/03. 로그인.md §6-11-1)를 들고 다닌다. 시험은 http 라 브라우저와 달리 Secure 쿠키를 손으로 싣는다.
 */
class Browser(
    private val port: Int,
    /** 같은 요청 사이에 100ms 넘게 띄운다 — 화면처럼. 서버는 100ms 안의 같은 요청을 409 로 거절한다 (docs/02. API 규칙.md §4-4). 거절을 시험할 때만 false */
    private val spaceRepeats: Boolean = true,
) {
    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()
    var cookie: String? = null
    private var cookieName = "__Host-sid"

    class Res(
        val status: Int,
        val body: JsonNode,
        val headers: Map<String, List<String>>,
    ) {
        fun code(): String? = body["code"]?.asString()

        fun message(): String? = body["message"]?.asString()

        override fun toString() = "$status $body"
    }

    fun postJson(
        path: String,
        text: String,
        headers: Map<String, String> = emptyMap(),
    ): Res {
        val r = send(path, text, headers)
        val body = runCatching { json.readTree(r.body()) }.getOrElse { json.createObjectNode() }
        return Res(r.statusCode(), body, r.headers().map())
    }

    fun post(
        path: String,
        body: Any = emptyMap<String, Any>(),
        headers: Map<String, String> = emptyMap(),
    ): Res = postJson(path, json.writeValueAsString(body), headers)

    fun postRaw(
        path: String,
        body: Any,
    ): Pair<Int, String> {
        val r = send(path, json.writeValueAsString(body), emptyMap())
        return r.statusCode() to r.body().removePrefix("")
    }

    /** 파일 올리기 — multipart/form-data 한 파일 */
    fun upload(
        path: String,
        number: String,
        fileName: String,
        bytes: ByteArray,
    ): Res = upload(path, mapOf("number" to number), fileName, bytes)

    /** 파일 올리기 — 글 칸 여럿 + 한 파일 */
    fun upload(
        path: String,
        fields: Map<String, String>,
        fileName: String,
        bytes: ByteArray,
    ): Res {
        val b = "----bo-test-boundary"
        val head =
            fields.entries.joinToString("") { (k, v) -> "--$b\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n" } +
                "--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        val body = head.toByteArray(Charsets.UTF_8) + bytes + "\r\n--$b--\r\n".toByteArray(Charsets.UTF_8)
        val q =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port$path"))
                .header("Content-Type", "multipart/form-data; boundary=$b")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        cookie?.let { q.header("Cookie", "$cookieName=$it") }
        val r = http.send(q.build(), HttpResponse.BodyHandlers.ofString())
        return Res(r.statusCode(), runCatching { json.readTree(r.body()) }.getOrElse { json.createObjectNode() }, r.headers().map())
    }

    private fun send(
        path: String,
        text: String,
        headers: Map<String, String>,
    ): HttpResponse<String> {
        if (spaceRepeats && path != "/api/auth/nonce") {
            // 봉투(sealed)는 서버처럼 비교에서 뺀다
            val tree = runCatching { json.readTree(text) }.getOrNull()
            (tree as? tools.jackson.databind.node.ObjectNode)?.remove("sealed")
            val key = "$path ${tree ?: text}"
            val wait = lastSent[key]?.let { REPEAT_GAP_NANOS - (System.nanoTime() - it) } ?: 0L
            if (wait > 0) Thread.sleep(wait / 1_000_000 + 1)
            lastSent[key] = System.nanoTime()
        }
        val b =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port$path"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(text))
        cookie?.let { b.header("Cookie", "$cookieName=$it") }
        headers.forEach(b::header)
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        // 서버가 준 이름 그대로 싣는다 — 설정에 따라 __Host-sid 또는 sid
        for (c in r.headers().allValues("Set-Cookie")) {
            val name = listOf("__Host-sid", "sid").firstOrNull { c.startsWith("$it=") } ?: continue
            cookieName = name
            cookie = c.substringAfter("=").substringBefore(';').ifEmpty { null }
        }
        return r
    }

    /** 봉투 — 1회용 번호를 받아 [values] 와 함께 [path] 를 AAD 로 봉한다 */
    fun seal(
        path: String,
        values: Map<String, String>,
    ): Map<String, String> = sealRaw(path) { nonce -> json.writeValueAsString(values + ("nonce" to nonce)) }

    /** 봉투 안 평문을 직접 — [plaintext] 는 1회용 번호를 받아 JSON 문자열을 만든다 (화면이 만들지 않는 글자를 넣어 볼 때) */
    fun sealRaw(
        path: String,
        plaintext: (String) -> String,
    ): Map<String, String> {
        val n = post("/api/auth/nonce").body
        val raw = Base64.getUrlDecoder().decode(n["encapsulationKey"].asString())
        val pub = KeyFactory.getInstance("ML-KEM").generatePublic(X509EncodedKeySpec(SPKI_PREFIX + raw))
        val enc = KEM.getInstance("ML-KEM").newEncapsulator(pub).encapsulate()
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(enc.key().encoded, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(path.toByteArray())
        val data = c.doFinal(plaintext(n["nonce"].asString()).toByteArray())
        val b64 = Base64.getUrlEncoder().withoutPadding()
        return mapOf("kem" to b64.encodeToString(enc.encapsulation()), "iv" to b64.encodeToString(iv), "data" to b64.encodeToString(data))
    }

    fun login(
        id: String,
        password: String,
    ): Res = post("/api/auth/login", mapOf("loginId" to id, "sealed" to seal("/api/auth/login", mapOf("password" to password))))

    /** 가입 요청 — ID 는 봉투 밖, 나머지 칸은 봉투에 넣는다 (docs/06. 사용자 관리.md §5-8) */
    fun signup(values: Map<String, String>): Res =
        post("/api/auth/signup", mapOf("loginId" to values["loginId"].orEmpty(), "sealed" to seal("/api/auth/signup", values - "loginId")))

    companion object {
        /** ML-KEM-1024 SubjectPublicKeyInfo 의 앞부분 — 원래 키 1568바이트 앞에 붙는다 */
        val SPKI_PREFIX: ByteArray =
            KeyPairGenerator
                .getInstance("ML-KEM-1024")
                .generateKeyPair()
                .public.encoded
                .let { it.copyOf(it.size - 1568) }

        private const val REPEAT_GAP_NANOS = 110_000_000L

        /** 모든 시험 브라우저가 함께 쓴다 — 로그인 전 서버는 IP 로 같은 요청을 가르고, 시험은 한 IP 에서 부른다 */
        private val lastSent = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }
}
