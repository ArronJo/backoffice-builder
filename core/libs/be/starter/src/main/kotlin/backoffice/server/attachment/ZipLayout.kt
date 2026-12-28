package backoffice.server.attachment

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * zip 구조 검사 — 중앙 디렉터리(파일 끝의 목록)로 항목을 찾고, 파일이 그 항목들로 **빈틈없이** 채워져 있는지 본다.
 *
 * zip 은 읽는 법이 둘이다. 앞에서부터 항목 머리글을 따라 읽는 법과 끝의 목록으로 찾는 법 — 둘이 다른 항목을 보게 만든 파일
 * (정상 문서 뒤에 다른 zip 을 이어 붙임 · 항목 사이나 압축 자료 안에 숨긴 항목)은 검사를 통과한 뒤 여는 프로그램에서 다른 내용이 된다.
 * 그래서 목록의 항목이 0 번지부터 겹침 · 빈틈 없이 이어지고, 목록 · 끝 기록이 바로 뒤따르며, 압축 자료가 적힌 크기를 정확히 쓰는 파일만 받는다.
 * 그런 파일은 어느 쪽으로 읽어도 같은 항목이 나온다. 평문은 메모리에서만 다룬다 (docs/21. 파일 저장.md §3-4 · §5)
 */
internal object ZipLayout {
    class Entry(
        val name: String,
        val method: Int,
        val compressedSize: Int,
        val dataStart: Int,
        /** 심볼릭 링크 — 만든 곳과 관계없이 바깥 속성의 파일 종류나 추가 칸이 링크를 가리킨다. 압축 검사가 거절한다 (docs/21. 파일 저장.md §4-9-6) */
        val link: Boolean,
        /** 크기를 뒤에 적는 항목(자료 설명 기록) — 앞에서부터 읽는 프로그램은 압축 자료가 끝나는 자리로 다음 항목을 찾는다 */
        val descriptor: Boolean,
    )

    /**
     * @return 목록의 항목들 — 항목이 [maxEntries] 보다 많으면 null
     * @throws IOException 구조가 위 조건에 맞지 않는다 (ZIP64 · 암호 · 여러 디스크 포함)
     */
    fun entries(
        raw: ByteArray,
        maxEntries: Int,
    ): List<Entry>? {
        val end = endRecord(raw)
        // ZIP64 위치 기록 — 끝 기록의 값이 보통이어도 바로 앞 20바이트에 이것이 있으면 다른 목록을 따라가는 프로그램이 있다 (보안 점검 F11, 2026-12-22)
        require(end < ZIP64_LOCATOR || u32(raw, end - ZIP64_LOCATOR) != ZIP64_LOCATOR_SIGNATURE)
        val count = u16(raw, end + END_COUNT)
        val dirSize = u32(raw, end + END_DIR_SIZE)
        val dirStart = u32(raw, end + END_DIR_START)
        require(u16(raw, end + END_DISK) == 0 && u16(raw, end + END_DIR_DISK) == 0 && u16(raw, end + END_DISK_COUNT) == count)
        require(count != U16_MAX && dirStart != U32_MAX && dirStart + dirSize == end.toLong())
        if (count > maxEntries) return null
        val out = ArrayList<Entry>(count)
        val names = HashSet<String>()
        var at = dirStart.toInt()
        var next = 0L
        repeat(count) {
            require(at + DIR_FIXED <= end && u32(raw, at) == DIR_SIGNATURE)
            val nameLength = u16(raw, at + DIR_NAME_LENGTH)
            val size = u32(raw, at + DIR_COMPRESSED)
            val local = u32(raw, at + DIR_LOCAL)
            require(u16(raw, at + DIR_FLAGS) and FLAG_ENCRYPTED == 0 && local == next && at + DIR_FIXED + nameLength <= end)
            val name = nameOf(raw.copyOfRange(at + DIR_FIXED, at + DIR_FIXED + nameLength), u16(raw, at + DIR_FLAGS) and FLAG_UTF8 != 0)
            // 이름을 다르게 읽을 여지를 없앤다 — \ 를 폴더 구분자로 읽는 프로그램이 있고, 유니코드 경로 추가 칸은 목록의 이름 대신 쓰인다
            require(name.none { it == '\\' || it.isISOControl() })
            rejectOtherName(raw, at + DIR_FIXED + nameLength, u16(raw, at + DIR_EXTRA_LENGTH))
            require(names.add(name.lowercase()))
            val dataStart = localData(raw, local.toInt(), at, nameLength, size, dirStart)
            val dataEnd = dataStart + size
            require(dataEnd <= dirStart)
            val link =
                (u32(raw, at + DIR_EXTERNAL) ushr 16).toInt() and S_IFMT == S_IFLNK ||
                    linkExtra(raw, at + DIR_FIXED + nameLength, u16(raw, at + DIR_EXTRA_LENGTH)) ||
                    linkExtra(raw, local.toInt() + LOCAL_FIXED + nameLength, u16(raw, local.toInt() + LOCAL_EXTRA_LENGTH))
            val descriptor = u16(raw, local.toInt() + LOCAL_FLAGS) and FLAG_DESCRIPTOR != 0
            out += Entry(name, u16(raw, at + DIR_METHOD), size.toInt(), dataStart.toInt(), link, descriptor)
            next = dataEnd + descriptorLength(raw, local.toInt(), dataEnd.toInt(), dirStart.toInt(), size, u32(raw, at + DIR_SIZE))
            at += DIR_FIXED + nameLength + u16(raw, at + DIR_EXTRA_LENGTH) + u16(raw, at + DIR_COMMENT_LENGTH)
        }
        require(at == end && next == dirStart)
        return out
    }

    /**
     * 항목 이름 — UTF-8 표시가 없고 UTF-8 로 읽히지 않으면 한국어 Windows 의 CP949 로 읽는다. 무조건 UTF-8 로 읽으면 한글이 모두 `\uFFFD` 로 바뀌어
     * 서로 다른 이름이 겹친 것으로 보인다. 어느 글자표로 읽어도 `.` · `/` · `\` 는 같은 자리에 있어 이름 검사는 달라지지 않는다
     */
    private fun nameOf(
        bytes: ByteArray,
        utf8: Boolean,
    ): String {
        for (charset in if (utf8) listOf(Charsets.UTF_8) else listOf(Charsets.UTF_8, CP949)) {
            try {
                return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                continue
            }
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** 항목을 풀어 [buffer] 에 담을 때마다 [each] 에 담긴 길이를 넘긴다. 압축 자료가 적힌 크기와 다르면 [IOException] */
    fun read(
        raw: ByteArray,
        entry: Entry,
        buffer: ByteArray,
        each: (Int) -> Unit,
    ) {
        when (entry.method) {
            METHOD_STORED -> {
                var done = 0
                while (done < entry.compressedSize) {
                    val n = minOf(buffer.size, entry.compressedSize - done)
                    System.arraycopy(raw, entry.dataStart + done, buffer, 0, n)
                    done += n
                    each(n)
                }
            }

            METHOD_DEFLATED -> {
                inflate(raw, entry, buffer, each)
            }

            else -> {
                throw IOException("zip")
            }
        }
    }

    /** 항목을 푼 내용을 흐름으로 연다 — [read] 로 크기 검사를 마친 항목에만 쓴다. 다 쓰면 닫는다 */
    fun open(
        raw: ByteArray,
        entry: Entry,
    ): InputStream {
        val data = ByteArrayInputStream(raw, entry.dataStart, entry.compressedSize)
        if (entry.method == METHOD_STORED) return data
        if (entry.method != METHOD_DEFLATED) throw IOException("zip")
        val inflater = Inflater(true)
        return object : InflaterInputStream(data, inflater) {
            override fun close() {
                super.close()
                inflater.end()
            }
        }
    }

    /** 추가 칸(id 2바이트 · 길이 2바이트 · 값)을 따라가며 유니코드 경로 칸(0x7075)이 있으면 거절한다 */
    private fun rejectOtherName(
        raw: ByteArray,
        start: Int,
        length: Int,
    ) {
        val end = start + length
        var at = start
        while (at + EXTRA_HEAD <= end) {
            val id = u16(raw, at)
            val size = u16(raw, at + 2)
            require(id != EXTRA_UNICODE_PATH && at + EXTRA_HEAD + size <= end)
            at += EXTRA_HEAD + size
        }
    }

    /**
     * 추가 칸이 심볼릭 링크를 가리키는가 — [rejectOtherName] 으로 칸의 경계를 확인한 뒤에 부른다 (보안 점검 F20).
     * `xl`(0x6c78)은 파일 종류를 다시 적는 칸이라 있기만 해도 링크로 본다. ASi Unix(0x756e)는 CRC 뒤의 파일 종류,
     * PKWARE Unix(0x000d)는 고정 12바이트 뒤에 링크 대상이 붙는지를 본다.
     */
    private fun linkExtra(
        raw: ByteArray,
        start: Int,
        length: Int,
    ): Boolean {
        val end = start + length
        var at = start
        while (at + EXTRA_HEAD <= end) {
            val size = u16(raw, at + 2)
            val link =
                when (u16(raw, at)) {
                    EXTRA_LIBARCHIVE -> true
                    EXTRA_ASI_UNIX -> size >= ASI_MODE_END && u16(raw, at + EXTRA_HEAD + ASI_MODE) and S_IFMT == S_IFLNK
                    EXTRA_PKWARE_UNIX -> size > PKWARE_UNIX_FIXED
                    else -> false
                }
            if (link) return true
            at += EXTRA_HEAD + size
        }
        return false
    }

    private fun inflate(
        raw: ByteArray,
        entry: Entry,
        buffer: ByteArray,
        each: (Int) -> Unit,
    ) {
        val inflater = Inflater(true)
        try {
            inflater.setInput(raw, entry.dataStart, entry.compressedSize)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                // 더 나올 것이 없으면 멈춘다 — 입력이 모자라거나 사전을 바라는 자료에서 돌지 않게
                if (n == 0 && !inflater.finished()) break
                if (n > 0) each(n)
            }
            // 압축 자료가 일찍 끝나면 남은 자리에 다른 항목을 숨길 수 있다
            require(inflater.finished() && inflater.bytesRead == entry.compressedSize.toLong())
        } catch (_: DataFormatException) {
            throw IOException("zip")
        } finally {
            inflater.end()
        }
    }

    /**
     * 끝 기록 — 파일의 맨 끝에 정확히 놓여야 한다(뒤에 다른 것이 붙지 않는다). 뒤에서 처음 만나는 표시가 그것이어야 한다 —
     * 건너뛰고 앞의 것을 고르면, 설명 칸에 숨긴 가짜 끝 기록을 고르는 프로그램이 다른 목록을 읽는다 (보안 점검 F12, 2026-12-22)
     */
    private fun endRecord(raw: ByteArray): Int {
        val last = raw.size - END_FIXED
        for (i in last downTo maxOf(0, last - U16_MAX)) {
            if (u32(raw, i) != END_SIGNATURE) continue
            require(i + END_FIXED + u16(raw, i + END_COMMENT_LENGTH) == raw.size)
            return i
        }
        throw IOException("zip")
    }

    /** 항목 머리글 — 이름과 크기가 목록과 같아야 한다. @return 압축 자료가 시작하는 자리 */
    private fun localData(
        raw: ByteArray,
        local: Int,
        dirEntry: Int,
        nameLength: Int,
        size: Long,
        dirStart: Long,
    ): Long {
        require(local + LOCAL_FIXED <= dirStart && u32(raw, local) == LOCAL_SIGNATURE && u16(raw, local + LOCAL_NAME_LENGTH) == nameLength)
        val dataStart = local.toLong() + LOCAL_FIXED + nameLength + u16(raw, local + LOCAL_EXTRA_LENGTH)
        require(dataStart <= dirStart)
        rejectOtherName(raw, local + LOCAL_FIXED + nameLength, u16(raw, local + LOCAL_EXTRA_LENGTH))
        for (i in 0 until nameLength) require(raw[local + LOCAL_FIXED + i] == raw[dirEntry + DIR_FIXED + i])
        val flags = u16(raw, local + LOCAL_FLAGS)
        require(flags and FLAG_ENCRYPTED == 0 && u16(raw, local + LOCAL_METHOD) == u16(raw, dirEntry + DIR_METHOD))
        // 크기를 뒤에 적는 항목(자료 설명 기록)이 아니면 머리글의 크기도 같아야 한다
        if (flags and FLAG_DESCRIPTOR == 0) require(u32(raw, local + LOCAL_COMPRESSED) == size)
        return dataStart
    }

    /**
     * 자료 설명 기록의 길이 — 표시(4바이트)가 있는 판 16, 없는 판 12, 쓰지 않는 항목은 0.
     * 흘려 쓰는 프로그램(Apache POI 의 큰 엑셀 내보내기)은 크기를 8바이트씩 적어 24 — 두 크기가 목록과 같을 때만 그 판으로 본다
     */
    private fun descriptorLength(
        raw: ByteArray,
        local: Int,
        dataEnd: Int,
        dirStart: Int,
        packed: Long,
        unpacked: Long,
    ): Int =
        when {
            u16(raw, local + LOCAL_FLAGS) and FLAG_DESCRIPTOR == 0 -> 0

            dataEnd + DESCRIPTOR_WIDE <= dirStart && u32(raw, dataEnd) == DESCRIPTOR_SIGNATURE &&
                u64Is(raw, dataEnd + DESCRIPTOR_SIZES, packed) && u64Is(raw, dataEnd + DESCRIPTOR_SIZES + Long.SIZE_BYTES, unpacked) -> DESCRIPTOR_WIDE

            dataEnd + DESCRIPTOR_SIGNED <= dirStart && u32(raw, dataEnd) == DESCRIPTOR_SIGNATURE -> DESCRIPTOR_SIGNED

            else -> DESCRIPTOR_PLAIN
        }

    private fun require(ok: Boolean) {
        if (!ok) throw IOException("zip")
    }

    private fun u16(
        raw: ByteArray,
        at: Int,
    ): Int {
        if (at < 0 || at + 2 > raw.size) throw IOException("zip")
        return (raw[at].toInt() and BYTE) or ((raw[at + 1].toInt() and BYTE) shl 8)
    }

    private fun u32(
        raw: ByteArray,
        at: Int,
    ): Long = u16(raw, at).toLong() or (u16(raw, at + 2).toLong() shl 16)

    private fun u64Is(
        raw: ByteArray,
        at: Int,
        value: Long,
    ) = u32(raw, at) == value && u32(raw, at + Int.SIZE_BYTES) == 0L

    private const val BYTE = 0xFF
    private const val U16_MAX = 0xFFFF
    private const val U32_MAX = 0xFFFFFFFFL
    private const val METHOD_STORED = 0
    const val METHOD_DEFLATED = 8
    private const val FLAG_ENCRYPTED = 0x1
    private const val FLAG_DESCRIPTOR = 0x8
    private const val FLAG_UTF8 = 0x800

    /** 한국어 Windows 의 글자표 */
    val CP949: Charset = Charset.forName("x-windows-949")
    private const val EXTRA_HEAD = 4
    private const val EXTRA_UNICODE_PATH = 0x7075
    private const val EXTRA_LIBARCHIVE = 0x6c78
    private const val EXTRA_ASI_UNIX = 0x756e
    private const val ASI_MODE = 4
    private const val ASI_MODE_END = 6
    private const val EXTRA_PKWARE_UNIX = 0x000d
    private const val PKWARE_UNIX_FIXED = 12

    private const val END_SIGNATURE = 0x06054b50L
    private const val END_FIXED = 22
    private const val END_DISK = 4
    private const val END_DIR_DISK = 6
    private const val END_DISK_COUNT = 8
    private const val END_COUNT = 10
    private const val END_DIR_SIZE = 12
    private const val END_DIR_START = 16
    private const val END_COMMENT_LENGTH = 20

    private const val ZIP64_LOCATOR = 20
    private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50L

    private const val DIR_SIGNATURE = 0x02014b50L
    private const val DIR_FIXED = 46
    private const val DIR_FLAGS = 8
    private const val DIR_METHOD = 10
    private const val DIR_COMPRESSED = 20
    private const val DIR_SIZE = 24
    private const val DIR_NAME_LENGTH = 28
    private const val DIR_EXTRA_LENGTH = 30
    private const val DIR_COMMENT_LENGTH = 32
    private const val DIR_EXTERNAL = 38
    private const val DIR_LOCAL = 42
    private const val S_IFMT = 0xF000
    private const val S_IFLNK = 0xA000

    private const val LOCAL_SIGNATURE = 0x04034b50L
    private const val LOCAL_FIXED = 30
    private const val LOCAL_FLAGS = 6
    private const val LOCAL_METHOD = 8
    private const val LOCAL_COMPRESSED = 18
    private const val LOCAL_NAME_LENGTH = 26
    private const val LOCAL_EXTRA_LENGTH = 28

    private const val DESCRIPTOR_SIGNATURE = 0x08074b50L
    private const val DESCRIPTOR_SIGNED = 16
    private const val DESCRIPTOR_PLAIN = 12
    private const val DESCRIPTOR_WIDE = 24
    private const val DESCRIPTOR_SIZES = 8
}
