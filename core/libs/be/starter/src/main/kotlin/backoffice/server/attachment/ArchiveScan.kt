package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * 압축 첨부의 안 목록 검사 (docs/21. 파일 저장.md §4-9) — 이름만 읽고 내용은 풀지 않는다.
 * 실행 파일 · 매크로 문서 · 다른 압축 파일 · 폴더 밖을 가리키는 이름 · 암호가 있으면 거절한다.
 * zip 은 오피스 검사와 같은 [ZipLayout] 으로 읽는다(빈틈 없는 구조만), tar · 7z 는 Apache Commons Compress 로 읽는다.
 * 이름으로만 판정한다 — 확장자를 바꾼 실행 파일은 막지 못한다 (§4-9 의 한계).
 */
internal object ArchiveScan {
    const val MAX_ENTRIES = 10_000

    /** 7z 목록을 풀 때 쓰는 메모리 상한 — 목록이 LZMA 로 눌려 있어 사전 크기만큼 잡는다 */
    private const val SEVEN_Z_MEMORY_KIB = 64 * 1024

    fun zip(raw: ByteArray) {
        val entries =
            try {
                ZipLayout.entries(raw, MAX_ENTRIES)
            } catch (_: IOException) {
                throw unreadable()
            } catch (_: IndexOutOfBoundsException) {
                throw unreadable()
            } ?: throw tooMany()
        entries.forEach { name(it.name) }
    }

    fun tar(raw: ByteArray) {
        try {
            TarArchiveInputStream(ByteArrayInputStream(raw)).use { s ->
                var n = 0
                while (true) {
                    val e = s.nextEntry ?: break
                    if (++n > MAX_ENTRIES) throw tooMany()
                    name(e.name)
                }
                if (n == 0) throw unreadable()
            }
        } catch (_: IOException) {
            throw unreadable()
        }
    }

    fun sevenZ(raw: ByteArray) {
        try {
            SevenZFile
                .builder()
                .setSeekableByteChannel(SeekableInMemoryByteChannel(raw))
                .setMaxMemoryLimitKiB(SEVEN_Z_MEMORY_KIB)
                .get()
                .use { f ->
                    var n = 0
                    for (e in f.entries) {
                        if (++n > MAX_ENTRIES) throw tooMany()
                        if (e.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true) throw encrypted()
                        name(e.name)
                    }
                }
        } catch (_: PasswordRequiredException) {
            throw encrypted()
        } catch (_: IOException) {
            throw unreadable()
        }
    }

    /** 항목 이름 하나를 판정한다 — [where] 는 안내 문구의 그릇 이름 (메일 첨부도 같은 규칙, [MailScan]) */
    fun name(
        raw: String?,
        where: String = "압축 파일",
    ) {
        val n = raw?.replace('\\', '/') ?: return
        if (n.isBlank()) return
        if (n.startsWith("/") || DRIVE.containsMatchIn(n) || n.split('/').any { it.trim() == ".." }) {
            throw ApiException.invalid("$where 안에 폴더 밖을 가리키는 이름이 있어 올릴 수 없습니다.")
        }
        if (n.endsWith("/")) return
        // Windows 는 끝의 점 · 빈칸을 지우고 연다 — `a.exe.` 도 실행 파일이다
        val last = n.substringAfterLast('/').trimEnd('.', ' ').lowercase()
        val ext = last.substringAfterLast('.', "")
        if (ext in EXECUTABLE) throw ApiException.invalid("$where 안에 실행할 수 있는 파일(.$ext)이 있어 올릴 수 없습니다.")
        if (ext in ARCHIVES) throw ApiException.invalid("$where 안에 ${if (where == "압축 파일") "다른 " else ""}압축 파일(.$ext)이 있어 올릴 수 없습니다. 안의 내용을 확인할 수 없습니다.")
    }

    private fun unreadable() = ApiException.invalid("압축 파일을 읽을 수 없습니다.")

    private fun tooMany() = ApiException.invalid("압축 파일 안의 파일이 너무 많습니다. ${"%,d".format(MAX_ENTRIES)}개까지 올릴 수 있습니다.")

    private fun encrypted() = ApiException.invalid("암호가 걸린 압축 파일은 올릴 수 없습니다. 안의 내용을 확인할 수 없습니다.")

    private val DRIVE = Regex("^[A-Za-z]:")

    /** 실행 · 스크립트 · 설치 · 바로가기 · 매크로 문서 · 브라우저가 실행하는 문서 */
    val EXECUTABLE =
        setOf(
            "exe",
            "dll",
            "com",
            "scr",
            "pif",
            "cpl",
            "msi",
            "msp",
            "msc",
            "sys",
            "drv",
            "ocx",
            "bat",
            "cmd",
            "ps1",
            "psm1",
            "psd1",
            "vbs",
            "vbe",
            "js",
            "jse",
            "mjs",
            "wsf",
            "wsh",
            "wsc",
            "hta",
            "sct",
            "jar",
            "class",
            "sh",
            "bash",
            "zsh",
            "csh",
            "ksh",
            "command",
            "app",
            "apk",
            "dmg",
            "pkg",
            "deb",
            "rpm",
            "lnk",
            "url",
            "reg",
            "inf",
            "scf",
            "gadget",
            "appx",
            "msix",
            "appref-ms",
            "iso",
            "img",
            "vhd",
            "vhdx",
            "xlsm",
            "xltm",
            "xlam",
            "docm",
            "dotm",
            "pptm",
            "potm",
            "ppsm",
            "ppam",
            "sldm",
            "html",
            "htm",
            "xhtml",
            "svg",
            "mht",
            "mhtml",
            "chm",
        )

    /** 안을 볼 수 없는 압축 — 한 겹만 본다 */
    val ARCHIVES = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "z", "lz", "lzma", "zst", "cab", "arj", "lzh", "ace", "alz", "egg")
}
