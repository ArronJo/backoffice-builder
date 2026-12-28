package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.archivers.tar.TarUtils
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * 압축 첨부의 안 목록 검사 (docs/21. 파일 저장.md §4-9) — 이름만 읽고 내용은 풀지 않는다.
 * 실행 파일 · 매크로 문서 · 다른 압축 파일 · 폴더 밖을 가리키는 이름 · 이름 없는 항목 · 링크 · 암호가 있으면 거절한다.
 * zip 은 오피스 검사와 같은 [ZipLayout] 으로 읽는다(빈틈 없는 구조만), tar · 7z 는 Apache Commons Compress 로 읽는다.
 * 7z 는 머리글을 [SevenZHeader] 로 먼저 검사한다 — 눌린 머리글을 푸는 폭탄을 막는다.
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
        for (e in entries) {
            entry(e.name, mail = true)
            if (e.link) throw link()
        }
        try {
            exactEnds(raw, entries)
        } catch (_: IOException) {
            throw unreadable()
        }
    }

    /**
     * 크기를 뒤에 적는 항목은 압축 자료가 적힌 크기에서 정확히 끝나는지 풀어 본다 — 일찍 끝나면 그 뒤에 숨긴 항목을 앞에서부터 읽는 프로그램이
     * 꺼낸다 (보안 점검 F13, 2026-12-22). deflate 만 끝나는 자리를 스스로 알리므로 다른 방식은 받지 않는다. 푼 내용은 버린다
     */
    private fun exactEnds(
        raw: ByteArray,
        entries: List<ZipLayout.Entry>,
    ) {
        val buffer = ByteArray(BUFFER_BYTES)
        var left = MAX_UNPACKED
        for (e in entries) {
            if (!e.descriptor || e.compressedSize == 0) continue
            if (e.method != ZipLayout.METHOD_DEFLATED) throw unreadable()
            ZipLayout.read(raw, e, buffer) { n ->
                left -= n
                if (left < 0) throw ApiException.invalid("압축을 풀면 너무 커서 올릴 수 없습니다.")
            }
        }
    }

    fun tar(raw: ByteArray) {
        val list = ArrayList<TarLinks.Item>()
        try {
            HeaderChecked(raw).use { s ->
                while (true) {
                    val e = s.nextEntry ?: break
                    if (list.size >= MAX_ENTRIES) throw tooMany()
                    entry(e.name)
                    // 성긴 파일의 진짜 이름 칸 — Commons Compress 는 다른 성긴 파일 칸이 함께 있을 때만 읽지만 bsdtar 는 이것만 있어도 이 이름으로 푼다
                    e.getExtraPaxHeader(SPARSE_NAME)?.let { if (it != e.name) throw unreadable() }
                    // 모르는 종류 · 본문이 달린 링크와 폴더는 푸는 프로그램마다 다음 머리글의 자리를 다르게 센다
                    if (e.linkFlag !in TAR_FILES && (e.linkFlag !in TAR_EMPTY || e.size != 0L)) throw unreadable()
                    list += TarLinks.Item(e.name, if (e.isSymbolicLink) e.linkName.orEmpty() else null, if (e.isLink) e.linkName.orEmpty() else null)
                }
            }
        } catch (_: IOException) {
            throw unreadable()
        }
        if (list.isEmpty()) throw unreadable()
        if (TarLinks.escapes(list)) throw ApiException.invalid("압축 파일 안에 폴더 밖을 가리키는 링크가 있어 올릴 수 없습니다.")
    }

    /**
     * 머리글 블록마다 본다 — 검사합이 틀리면 거절한다. Commons Compress 는 그대로 읽지만 tar · bsdtar 는 그 블록을 버리고 다음 블록에서
     * 머리글을 찾으므로, 틀린 머리글의 본문에 숨긴 항목을 꺼낸다 (보안 점검 F7, 2026-12-22).
     * 전역 PAX 머리글(종류 `g`) · xstar 머리글(508 번지의 `tar\0`)이 있으면 읽기를 멈춘다.
     * 둘 다 푸는 프로그램마다 이름 · 링크를 다르게 읽는다. Commons Compress 는 전역 머리글을 항목으로 내주지 않아 여기서 본다.
     * `readRecord` 는 머리글 · 끝 표시 블록만 읽는다(본문은 읽지 않는다).
     */
    private class HeaderChecked(
        raw: ByteArray,
    ) : TarArchiveInputStream(ByteArrayInputStream(raw)) {
        /** 다음 항목에 붙을 머리글 종류 — 긴 이름(L) · 긴 링크(K) · PAX(x) */
        private val pending = HashSet<Byte>()

        override fun readRecord(): ByteArray? =
            super.readRecord()?.also { r ->
                if (r.size < XSTAR_END) return@also
                val type = r[TYPE_AT]
                // 항목 하나에 같은 종류가 둘이거나 GNU 방식과 PAX 방식이 섞이면 어느 이름을 쓰는지가 프로그램마다 다르다
                if (type !in NAME_HEADERS) {
                    pending.clear()
                } else if (!pending.add(type) || (pending.any { it in GNU_HEADERS } && pending.any { it !in GNU_HEADERS })) {
                    throw IOException("name header")
                }
                if (r.any { it != 0.toByte() } && !TarUtils.verifyCheckSum(r)) throw IOException("checksum")
                if (r[TYPE_AT] == TarConstants.LF_PAX_GLOBAL_EXTENDED_HEADER) throw IOException("pax global")
                if (XSTAR.indices.all { r[XSTAR_AT + it] == XSTAR[it] }) throw IOException("xstar")
            }
    }

    fun sevenZ(raw: ByteArray) {
        try {
            SevenZHeader.check(raw)
            SevenZFile
                .builder()
                .setSeekableByteChannel(SeekableInMemoryByteChannel(raw))
                .setMaxMemoryLimitKiB(SEVEN_Z_MEMORY_KIB)
                .get()
                .use { f ->
                    var n = 0
                    for (e in f.entries) {
                        if (++n > MAX_ENTRIES) throw tooMany()
                        entry(e.name)
                        // 이름 끝의 `/` 는 폴더라는 뜻이라 확장자를 보지 않는다 — 폴더가 아닌데 붙어 있으면 떼고 파일로 푸는 프로그램이 있다
                        if (!e.isDirectory && e.name.endsWith("/")) throw unreadable()
                        if (e.hasWindowsAttributes && sevenZLink(e.windowsAttributes, e.isDirectory)) throw link()
                    }
                }
        } catch (_: PasswordRequiredException) {
            throw encrypted()
        } catch (_: IOException) {
            throw unreadable()
        }
    }

    /** 7z 속성 — 높은 16비트의 Unix 파일 종류가 심볼릭 링크이거나, 폴더가 아닌데 Windows 재분석 지점(심볼릭 링크 · 연결) */
    private fun sevenZLink(
        attributes: Int,
        directory: Boolean,
    ) = (attributes ushr 16) and S_IFMT == S_IFLNK || (!directory && attributes and REPARSE_POINT != 0)

    /** 압축 안 항목 — 이름이 없으면 거절한다(푸는 프로그램이 이름을 지어 붙인다) */
    private fun entry(
        raw: String?,
        mail: Boolean = false,
    ) {
        if (raw.isNullOrBlank()) throw ApiException.invalid("압축 파일 안에 이름이 없는 항목이 있어 올릴 수 없습니다.")
        name(raw, mail)
    }

    /** 항목 이름 하나를 판정한다 — [mail] 은 메일(eml)을 받는 그릇인가(zip 만) */
    fun name(
        raw: String?,
        mail: Boolean = false,
    ) {
        val n = raw ?: return
        if (n.isBlank()) return
        if (n.startsWith("/") || n.startsWith("\\") || DRIVE.containsMatchIn(n) || n.split('/', '\\').any { it.trim() == ".." }) {
            throw ApiException.invalid("압축 파일 안에 폴더 밖을 가리키는 이름이 있어 올릴 수 없습니다.")
        }
        // 폴더 구분 `/` 로 나눈 조각마다 파일 이름 글자 규칙 (§4-10)
        n.split('/').forEach { FileNames.check(it, "압축 파일 안의 ") }
        // macOS 앱 · 설치 묶음은 파일이 아니라 폴더다 — 지나는 폴더 이름도 본다 (보안 점검 F23)
        n.split('/').map(::extension).firstOrNull { it in BUNDLES }?.let {
            throw ApiException.invalid("압축 파일 안에 실행할 수 있는 파일(.$it)이 있어 올릴 수 없습니다.")
        }
        if (n.endsWith("/")) return
        val ext = extension(n.substringAfterLast('/'))
        if (ext in EXECUTABLE) throw ApiException.invalid("압축 파일 안에 실행할 수 있는 파일(.$ext)이 있어 올릴 수 없습니다.")
        if (ext in ARCHIVES) throw ApiException.invalid("압축 파일 안에 다른 압축 파일(.$ext)이 있어 올릴 수 없습니다. 안의 내용을 확인할 수 없습니다.")
        if (ext == "eml" && !mail) throw ApiException.invalid("메일 파일(.eml)은 zip 으로 압축한 것만 올릴 수 있습니다.")
    }

    /** Windows 는 끝의 점 · 빈칸을 지우고 연다 — `a.exe.` 도 실행 파일이다 */
    private fun extension(name: String) = name.trimEnd('.', ' ').lowercase().substringAfterLast('.', "")

    private fun unreadable() = ApiException.invalid("압축 파일을 읽을 수 없습니다.")

    private fun tooMany() = ApiException.invalid("압축 파일 안의 파일이 너무 많습니다. ${"%,d".format(MAX_ENTRIES)}개까지 올릴 수 있습니다.")

    private fun link() = ApiException.invalid("압축 파일 안에 링크(심볼릭 링크 · 재분석 지점)가 있어 올릴 수 없습니다.")

    private fun encrypted() = ApiException.invalid("암호가 걸린 압축 파일은 올릴 수 없습니다. 안의 내용을 확인할 수 없습니다.")

    private val DRIVE = Regex("^[A-Za-z]:")
    private const val S_IFMT = 0xF000
    private const val S_IFLNK = 0xA000
    private const val REPARSE_POINT = 0x400
    private const val TYPE_AT = 156

    /** 뒤 항목의 이름 · 링크를 적는 머리글 */
    private val GNU_HEADERS = setOf(TarConstants.LF_GNUTYPE_LONGNAME, TarConstants.LF_GNUTYPE_LONGLINK)
    private val NAME_HEADERS = GNU_HEADERS + setOf(TarConstants.LF_PAX_EXTENDED_HEADER_LC, TarConstants.LF_PAX_EXTENDED_HEADER_UC)
    private const val SPARSE_NAME = "GNU.sparse.name"

    /** 본문이 있는 tar 항목 — 보통 파일(옛 표기 0 · 연속 파일 7 포함) · GNU 성긴 파일 */
    private val TAR_FILES = setOf(TarConstants.LF_OLDNORM, TarConstants.LF_NORMAL, TarConstants.LF_CONTIG, TarConstants.LF_GNUTYPE_SPARSE)

    /** 본문이 없어야 하는 tar 항목 — 하드 링크 · 심볼릭 링크 · 장치 · 폴더 · FIFO */
    private val TAR_EMPTY =
        setOf(TarConstants.LF_LINK, TarConstants.LF_SYMLINK, TarConstants.LF_CHR, TarConstants.LF_BLK, TarConstants.LF_DIR, TarConstants.LF_FIFO)
    private const val BUFFER_BYTES = 65_536

    /** zip 을 풀어 보는 양의 상한 — 내용은 버리므로 메모리가 아니라 시간을 묶는다 */
    private const val MAX_UNPACKED = 2L * 1024 * 1024 * 1024
    private const val XSTAR_AT = 508
    private val XSTAR = byteArrayOf('t'.code.toByte(), 'a'.code.toByte(), 'r'.code.toByte(), 0)
    private const val XSTAR_END = 512

    /**
     * 실행 · 스크립트 · 설치 · 바로가기 · 매크로 문서 · 브라우저가 실행하는 문서.
     * 매크로를 담을 수 있는 옛 오피스 · Visio · OneNote · Access · Project · OpenDocument · 웹 쿼리 · Outlook 형식도 넣는다 (2026-12-21, 보안 점검 F16).
     * Windows 가 두 번 눌러 여는 설치 · 원격 접속 · 검색 바로가기 · 테마 형식도 넣는다 (2026-12-22, 보안 점검 F16).
     * Python 소스(py 등) · 인증서(cer · crt · der)는 업무로 주고받으므로 넣지 않는다 (사용자 결정, 2026-12-22).
     * 매크로가 없는 OOXML(docx · xlsx · pptx) · xml 은 넣지 않는다. pub(Publisher)은 SSH 공개 키 이름과 겹쳐 넣지 않는다.
     */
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
            "doc",
            "dot",
            "wbk",
            "wiz",
            "wll",
            "xls",
            "xlt",
            "xla",
            "xlm",
            "xlw",
            "xlsb",
            "xll",
            "ppt",
            "pps",
            "pot",
            "ppa",
            "vsd",
            "vss",
            "vst",
            "vsdm",
            "vssm",
            "vstm",
            "one",
            "onepkg",
            "rtf",
            "iqy",
            "dqy",
            "oqy",
            "rqy",
            "odc",
            "slk",
            "mdb",
            "mde",
            "mda",
            "mdw",
            "accdb",
            "accde",
            "accda",
            "accdr",
            "accdt",
            "accdu",
            "adp",
            "ade",
            "mpp",
            "mpt",
            "odt",
            "ods",
            "odp",
            "odb",
            "docxml",
            "dochtml",
            "docmhtml",
            "dothtml",
            "xlshtml",
            "xlsmhtml",
            "xlthtml",
            "ppthtml",
            "pptmhtml",
            "pptxml",
            "pothtml",
            "vsto",
            "deploy",
            "msg",
            "oft",
            "application",
            "xbap",
            "appxbundle",
            "msixbundle",
            "appinstaller",
            "msu",
            "mst",
            "diagcab",
            "wsb",
            "jnlp",
            "ps1xml",
            "psc1",
            "library-ms",
            "searchconnector-ms",
            "search-ms",
            "settingcontent-ms",
            "appcontent-ms",
            "website",
            "rdp",
            "theme",
            "themepack",
            "deskthemepack",
            "xht",
            "shtml",
            "shtm",
            "mpkg",
            "workflow",
            "kext",
            "prefpane",
            "odg",
            "odf",
            "odm",
            "ott",
            "ots",
            "otp",
            "otg",
            "fodt",
            "fods",
            "fodp",
            "fodg",
            "sxw",
            "sxc",
            "sxi",
            "sxd",
            "vdx",
            "vsx",
            "vtx",
        )

    /** macOS 가 폴더째로 실행 · 설치하는 묶음 */
    private val BUNDLES = setOf("app", "pkg", "mpkg", "workflow", "kext", "prefpane")

    /** 안을 볼 수 없는 압축 — 한 겹만 본다 */
    val ARCHIVES = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "z", "lz", "lzma", "zst", "cab", "arj", "lzh", "ace", "alz", "egg")
}
