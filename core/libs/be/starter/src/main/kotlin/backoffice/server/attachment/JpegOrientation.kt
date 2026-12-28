package backoffice.server.attachment

import java.awt.geom.AffineTransform
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 휴대폰 사진의 방향 — EXIF 를 지우기 전에 읽어 그림을 바로 세운다 (docs/21. 파일 저장.md §4-1) */
@Suppress("MagicNumber")
internal object JpegOrientation {
    /** 이 값부터는 가로 · 세로가 바뀐다 */
    const val SIDEWAYS = 5
    private const val MARK = 0xFF.toByte()
    private const val SOS = 0xDA.toByte()
    private const val APP1 = 0xE1.toByte()
    private val EXIF = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
    private const val ENTRY = 12
    private const val ORIENTATION: Short = 0x0112

    /**
     * JPEG 의 EXIF 방향 값(1 ~ 8, 없거나 읽을 수 없으면 1). 휴대폰은 누운 그림에 이 값만 달아 두므로, EXIF 를 지우기 전에 그림을 그만큼 돌리지 않으면
     * 세로 사진이 누워 보인다
     */
    fun of(raw: ByteArray): Int =
        runCatching {
            val b = ByteBuffer.wrap(raw)
            var at = 2
            while (raw[at] == MARK && raw[at + 1] != SOS) {
                val size = b.getShort(at + 2).toInt() and 0xFFFF
                if (raw[at + 1] == APP1 && raw.copyOfRange(at + 4, at + 4 + EXIF.size).contentEquals(EXIF)) {
                    val tiff = ByteBuffer.wrap(raw, at + 4 + EXIF.size, size - 2 - EXIF.size).slice()
                    if (tiff.get(0) == 'I'.code.toByte()) tiff.order(ByteOrder.LITTLE_ENDIAN)
                    val dir = tiff.getInt(4)
                    for (i in 0 until (tiff.getShort(dir).toInt() and 0xFFFF)) {
                        val entry = dir + 2 + i * ENTRY
                        if (tiff.getShort(entry) == ORIENTATION) return@runCatching tiff.getShort(entry + 8).toInt().takeIf { it in 1..8 } ?: 1
                    }
                    return@runCatching 1
                }
                at += 2 + size
            }
            1
        }.getOrDefault(1)

    /** EXIF 방향 값의 그림(너비 [w] · 높이 [h])을 바로 세우는 변환 */
    fun upright(
        orientation: Int,
        w: Double,
        h: Double,
    ): AffineTransform =
        when (orientation) {
            2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0)
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)
            4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h)
            5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)
            7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, h, w)
            8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)
            else -> AffineTransform()
        }
}
