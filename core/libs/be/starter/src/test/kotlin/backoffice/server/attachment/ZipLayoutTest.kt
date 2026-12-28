package backoffice.server.attachment

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** zip 구조 검사 — 앞에서부터 읽는 것과 끝의 목록으로 읽는 것이 다른 항목을 보게 만든 파일을 거절한다 */
class ZipLayoutTest {
    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun contents(raw: ByteArray): Map<String, String> {
        val buffer = ByteArray(64)
        return ZipLayout.entries(raw, 100)!!.associate { e ->
            val text = ByteArrayOutputStream()
            ZipLayout.read(raw, e, buffer) { n -> text.write(buffer, 0, n) }
            e.name to text.toString(Charsets.UTF_8)
        }
    }

    @Test
    fun `정상 zip 은 목록의 항목과 내용을 그대로 읽는다`() {
        val raw = zip("[Content_Types].xml" to "<Types/>", "xl/workbook.xml" to "x".repeat(5000))
        assertEquals(mapOf("[Content_Types].xml" to "<Types/>", "xl/workbook.xml" to "x".repeat(5000)), contents(raw))
        assertNull(ZipLayout.entries(raw, 1))
    }

    @Test
    fun `이어 붙인 zip · 뒤에 붙은 바이트 · 같은 이름 · 깨진 파일은 거절한다`() {
        val good = zip("[Content_Types].xml" to "<Types/>", "xl/workbook.xml" to "<workbook/>")
        val evil = zip("[Content_Types].xml" to "<Types/>", "xl/vbaProject.bin" to "macro")
        // 앞에서부터 읽으면 good 만, 끝의 목록으로 읽으면 evil 만 보인다
        assertThrows(IOException::class.java) { ZipLayout.entries(good + evil, 100) }
        assertThrows(IOException::class.java) { ZipLayout.entries(good + byteArrayOf(0, 0, 0, 0), 100) }
        assertThrows(IOException::class.java) { ZipLayout.entries(byteArrayOf(1, 2, 3) + good, 100) }
        assertThrows(IOException::class.java) { ZipLayout.entries(good.copyOf(good.size - 5), 100) }
        assertThrows(IOException::class.java) { ZipLayout.entries(ByteArray(10), 100) }
        // 압축 자료를 건드리면 읽다가 거절한다
        val broken = zip("a.xml" to "y".repeat(5000)).also { it[40] = (it[40].toInt() xor 0x55).toByte() }
        assertThrows(IOException::class.java) { contents(broken) }
    }

    @Test
    fun `크기를 8바이트씩 적은 자료 설명 기록도 읽고, 크기가 목록과 다르면 거절한다`() {
        // Apache POI 가 흘려 쓴 엑셀 — 자료 설명 기록 16바이트(표시 · CRC · 크기 둘)를 24바이트로 늘린 모양
        val raw = zip("a.xml" to "x".repeat(5000))
        val end = raw.size - 22
        val dir = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(end + 16)
        val sizes = ByteBuffer.wrap(raw, dir - 8, 8).order(ByteOrder.LITTLE_ENDIAN)
        val wide = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        repeat(2) { wide.putLong(sizes.getInt().toLong()) }
        val poi = raw.copyOf(dir - 8) + wide.array() + raw.copyOfRange(dir, raw.size)
        ByteBuffer.wrap(poi).order(ByteOrder.LITTLE_ENDIAN).putInt(end + 8 + 16, dir + 8)
        assertEquals(mapOf("a.xml" to "x".repeat(5000)), contents(poi))
        poi[dir + 7] = 1
        assertThrows(IOException::class.java) { ZipLayout.entries(poi, 100) }
    }

    @Test
    fun `한글 이름을 CP949 로 적은 zip 도 이름을 바르게 읽는다 — 서로 다른 이름을 겹친 것으로 보지 않는다`() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out, ZipLayout.CP949).use { z ->
            for (n in listOf("보고.txt", "회의.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(1)
                z.closeEntry()
            }
        }
        assertEquals(setOf("보고.txt", "회의.txt"), contents(out.toByteArray()).keys)
    }
}
