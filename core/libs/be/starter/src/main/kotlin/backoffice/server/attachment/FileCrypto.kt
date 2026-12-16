package backoffice.server.attachment

import backoffice.crypto.AesGcmCipher
import backoffice.crypto.Randoms

/**
 * 첨부 파일의 암호화 (docs/21. 파일 저장.md §3) — 본문은 파일마다 새로 만드는 256비트 파일 키로, 파일 키 · 파일 이름은 업로드 공용 키로 암호화한다.
 * 값마다 파일 ID 를 함께 묶는다(AAD) — 다른 파일의 본문 · 키 · 이름과 바꿔치기하면 풀리지 않는다 (§3-5)
 */
internal class FileCrypto(
    private val cipher: AesGcmCipher,
) {
    /** @return 디스크에 쓸 본문 암호문 · DB 에 둘 감싼 파일 키 */
    fun seal(
        id: String,
        plain: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val key = Randoms.bytes(AesGcmCipher.KEY_BYTES)
        try {
            return AesGcmCipher.sealOnce(key, bodyAad(id), plain) to cipher.encrypt(keyAad(id), key)
        } finally {
            key.fill(0)
        }
    }

    /**
     * 본문을 푼다 — 본문 머리의 키 ID 칸이 0 이면 파일 키, 아니면 공용 키로 본문을 암호화한 옛 방식이다 (§3-3 · §3-9).
     * 태그를 확인한 뒤에만 평문을 돌려준다 (§3-6)
     */
    fun open(
        id: String,
        wrappedKey: ByteArray?,
        body: ByteArray,
    ): ByteArray {
        if (!isFileKeyBody(body)) return openLegacy(id, body)
        val key = cipher.decrypt(keyAad(id), wrappedKey ?: throw AesGcmCipher.DecryptException("파일 키가 없다"))
        try {
            return AesGcmCipher.openOnce(key, bodyAad(id), body)
        } finally {
            key.fill(0)
        }
    }

    /** 옛 방식 본문 — 공용 키로 바로 암호화했다 */
    fun openLegacy(
        id: String,
        body: ByteArray,
    ): ByteArray = cipher.decrypt(bodyAad(id), body)

    fun encryptName(
        id: String,
        name: String,
    ): ByteArray = cipher.encrypt(nameAad(id), name.toByteArray(Charsets.UTF_8))

    fun decryptName(
        id: String,
        stored: ByteArray,
    ): String = String(cipher.decrypt(nameAad(id), stored), Charsets.UTF_8)

    /** 옛 공용 키로 감싼 [column] 값을 지금 공용 키로 다시 감싼다 (§3-7) */
    fun rewrap(
        column: String,
        id: String,
        stored: ByteArray,
    ): ByteArray {
        val aad = if (column == KEY_COLUMN) keyAad(id) else nameAad(id)
        val plain = cipher.decrypt(aad, stored)
        try {
            return cipher.encrypt(aad, plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun bodyAad(id: String) = "attachment:$id"

    private fun nameAad(id: String) = "attachment-name:$id"

    private fun keyAad(id: String) = "attachment-key:$id"

    companion object {
        const val KEY_COLUMN = "file_key"
        const val NAME_COLUMN = "name"

        /** 본문 머리 2바이트가 파일 키 방식인가 */
        fun isFileKeyBody(head: ByteArray): Boolean = head.size >= AesGcmCipher.KID_BYTES && AesGcmCipher.kidOf(head) == AesGcmCipher.ONE_TIME_KID
    }
}
