package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.imageio.ImageIO

/** 그림을 다시 만들 때의 방향 · 크기 (docs/21. 파일 저장.md §4-1) */
class ImageUploadTest {
    private val inspector = AttachmentInspector()

    private fun ok(
        name: String,
        raw: ByteArray,
    ) = inspector.inspect(name, raw)

    private fun rejected(
        name: String,
        raw: ByteArray,
    ): String = assertThrows<ApiException> { inspector.inspect(name, raw) }.message.orEmpty()

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** 왼쪽 위만 빨간 [w] × [h] JPEG 에 EXIF 방향 값을 단다 */
    private fun photo(
        orientation: Int,
        w: Int = 64,
        h: Int = 32,
    ): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h / 2) for (x in 0 until w / 2) img.setRGB(x, y, 0xFF0000)
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "jpeg", out)
        val tiff = "II".toByteArray() + bytes(42, 0, 8, 0, 0, 0, 1, 0, 0x12, 1, 3, 0, 1, 0, 0, 0, orientation, 0, 0, 0, 0, 0, 0, 0)
        val body = "Exif\u0000\u0000".toByteArray() + tiff
        val raw = out.toByteArray()
        return raw.copyOf(2) + bytes(0xFF, 0xE1, 0, body.size + 2) + body + raw.copyOfRange(2, raw.size)
    }

    @Test
    fun `휴대폰 세로 사진 — EXIF 를 지우기 전에 방향 값대로 돌려 바로 세운다`() {
        // 방향 값 → 바로 세웠을 때 빨간 자리 (오른쪽인가, 아래인가)
        val red = mapOf(1 to (0 to 0), 2 to (1 to 0), 3 to (1 to 1), 4 to (0 to 1), 5 to (0 to 0), 6 to (1 to 0), 7 to (1 to 1), 8 to (0 to 1), 9 to (0 to 0))
        for ((o, at) in red) {
            val img = ImageIO.read(ByteArrayInputStream(ok("a.jpg", photo(o)).bytes))
            assertEquals(if (o in 5..8) 32 to 64 else 64 to 32, img.width to img.height, "방향 $o")
            for (dx in 0..1) {
                for (dy in 0..1) {
                    val r = img.getRGB(img.width / 4 + dx * img.width / 2, img.height / 4 + dy * img.height / 2) shr 16 and 0xFF
                    assertEquals(dx to dy == at, r > 128, "방향 $o 자리 $dx,$dy")
                }
            }
        }
    }

    @Test
    fun `다시 만들면 30MB 를 넘는 그림은 거절한다`() {
        // 화소마다 다른 값이라 다시 만들면 눌리지 않는다
        val img = BufferedImage(4000, 3000, BufferedImage.TYPE_INT_RGB)
        val random = Random(1)
        for (y in 0 until 3000) for (x in 0 until 4000) img.setRGB(x, y, random.nextInt())
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        assertTrue("30MB" in rejected("a.png", out.toByteArray()))
    }
}
