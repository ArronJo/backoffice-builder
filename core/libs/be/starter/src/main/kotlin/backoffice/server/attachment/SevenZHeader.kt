package backoffice.server.attachment

import org.apache.commons.compress.PasswordRequiredException
import org.tukaani.xz.LZMA2InputStream
import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * 7z 머리글 사전 검사 (docs/21. 파일 저장.md §4-9-7) — **직접 만든 해석기** 다.
 *
 * Commons Compress 1.28.0 `SevenZFile` 은 목록을 주기 전에 눌린 머리글(kEncodedHeader)을 머리글이 정한 풀기 단계(coder)대로 푼다.
 * `setMaxMemoryLimitKiB` 는 그 단계의 수 · 종류 · 풀린 크기를 묶지 못하고, 머리글의 개수 칸만큼 BitSet 을 잡는다.
 * 그 상한을 걸 수단을 라이브러리가 주지 않아, 같은 순서(readStartHeader → readEncodedHeader → readStreamsInfo ·
 * PackInfo · UnpackInfo · Folder → readHeader 의 sanityCheck)로 머리글을 먼저 읽어 크기 · 개수만 본다.
 * 풀기는 직접 하지 않고 XZ for Java(Commons Compress 가 쓰는 것과 같은 라이브러리)에 맡긴다.
 * 라이브러리와 다르게 읽을 수 있는 머리글은 받지 않는다 — 검사한 목록과 푸는 프로그램이 보는 목록이 달라지는 틈을 없앤다 (소스 검수 2026-12-27).
 * 교차 검증: `UploadTypeTest` 가 Commons Compress 가 만든 7z 를 이 검사와 `SevenZFile` 둘 다로 읽는다.
 *
 * @throws IOException 위 조건에 맞지 않는다 (읽을 수 없는 압축으로 거절)
 * @throws PasswordRequiredException 머리글이 AES 로 암호화돼 있다
 */
internal object SevenZHeader {
    /** 머리글의 개수 칸 상한 — 항목 상한 10,000(`ArchiveScan.MAX_ENTRIES`)보다 넉넉히 */
    const val MAX_COUNT = 100_000

    /**
     * 폴더 하나의 단계 · 입력 · 출력 수 상한 — 7-Zip 도 폴더 하나에 64개까지만 읽는다.
     * Commons Compress 는 입출력 연결을 하나씩 처음부터 찾아 수의 제곱만큼 걸린다(100,000개면 29KB 파일이 약 10초)
     */
    const val MAX_FOLDER_STREAMS = 64

    /** 눌린 머리글을 푼 크기 상한 — 항목 10,000개의 이름 · 시각 · 속성이 들어가는 크기 */
    const val MAX_HEADER_UNPACK = 16 * 1024 * 1024

    /** 눌린 머리글의 사전 크기 상한 — `ArchiveScan` 이 SevenZFile 에 주는 메모리 상한과 같다 */
    const val MAX_DICT = 64L * 1024 * 1024

    fun check(raw: ByteArray) {
        // readHeaders · readStartHeader — 서명 · 판 · 시작 머리글 CRC · 다음 머리글 위치 · CRC
        need(raw.size >= SIGNATURE_HEADER_SIZE && raw.copyOf(SIGNATURE.size).contentEquals(SIGNATURE) && raw[VERSION_MAJOR] == 0.toByte())
        val start = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        need(crc(raw, START_HEADER, START_HEADER_SIZE) == start.getInt(START_CRC).toLong() and U32)
        val offset = start.getLong(START_HEADER)
        val size = start.getLong(START_HEADER + 8)
        need(offset >= 0 && size >= 0 && offset <= raw.size - SIGNATURE_HEADER_SIZE && size <= raw.size - SIGNATURE_HEADER_SIZE - offset)
        val at = (SIGNATURE_HEADER_SIZE + offset).toInt()
        need(crc(raw, at, size.toInt()) == start.getInt(START_HEADER + 16).toLong() and U32)
        // initializeArchive
        var h = ByteBuffer.wrap(raw, at, size.toInt()).slice().order(ByteOrder.LITTLE_ENDIAN)
        var nid = u8(h)
        if (nid == ENCODED_HEADER) {
            h = decoded(raw, h)
            nid = u8(h)
        }
        need(nid == HEADER)
        header(h, raw.size)
    }

    /** readEncodedHeader — 폴더 하나 · 단계 하나(LZMA · LZMA2) · 사전 64MiB · 풀린 크기 16MiB 만 받는다. 7-Zip 은 머리글을 LZMA 단계 하나로 쓴다 */
    private fun decoded(
        raw: ByteArray,
        h: ByteBuffer,
    ): ByteBuffer {
        val s = Streams(raw.size)
        streams(h, s)
        val folder = s.folders.singleOrNull() ?: throw IOException("7z")
        if (folder.coders.any { it.aes }) throw PasswordRequiredException("7z")
        val coder = folder.coders.singleOrNull() ?: throw IOException("7z")
        need(coder.simple && s.packSizes.size == 1 && folder.unpackSizes.size == 1)
        val unpack = folder.unpackSizes[0]
        need(unpack <= MAX_HEADER_UNPACK)
        val props = coder.props ?: throw IOException("7z")
        val input = ByteArrayInputStream(raw, (SIGNATURE_HEADER_SIZE + s.packPos).toInt(), s.packSizes[0].toInt())
        // LZMADecoder · LZMA2Decoder 와 같은 속성 해석
        val stream: InputStream =
            try {
                decoder(coder, props, input, unpack)
            } catch (_: IllegalArgumentException) {
                throw IOException("7z")
            }
        val out = stream.use { it.readNBytes(unpack.toInt()) }
        need(out.size.toLong() == unpack)
        return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun decoder(
        coder: Coder,
        props: ByteArray,
        input: InputStream,
        unpack: Long,
    ): InputStream =
        when {
            coder.id.contentEquals(LZMA) && props.size == LZMA_PROPS -> {
                val dict =
                    ByteBuffer
                        .wrap(props, 1, 4)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .int
                        .toLong() and U32
                need(dict <= MAX_DICT)
                LZMAInputStream(input, unpack, props[0], dict.toInt()).apply { enableRelaxedEndCondition() }
            }

            coder.id.contentEquals(LZMA2) && props.size == 1 -> {
                val bits = props[0].toInt() and BYTE
                need(bits <= LZMA2_DICT_BITS_MAX)
                val dict = if (bits == LZMA2_DICT_BITS_MAX) U32 else (2L or (bits and 1).toLong()) shl (bits / 2 + LZMA2_DICT_SHIFT)
                need(dict <= MAX_DICT)
                LZMA2InputStream(input, dict.toInt())
            }

            else -> {
                throw IOException("7z")
            }
        }

    /** sanityCheckAndCollectStatistics */
    private fun header(
        h: ByteBuffer,
        fileSize: Int,
    ) {
        var nid = u8(h)
        if (nid == ARCHIVE_PROPERTIES) {
            while (uint64(h) != END.toLong()) skip(h, size(h))
            nid = u8(h)
        }
        need(nid != ADDITIONAL_STREAMS_INFO)
        if (nid == MAIN_STREAMS_INFO) {
            val s = Streams(fileSize)
            streams(h, s)
            // 머리글은 두고 내용만 암호화한 7z — Commons Compress 의 목록에는 암호 여부가 나오지 않는다 (보안 점검 F19)
            if (s.folders.any { f -> f.coders.any { it.aes } }) throw PasswordRequiredException("7z")
            nid = u8(h)
        }
        if (nid == FILES_INFO) {
            files(h)
            nid = u8(h)
        }
        need(nid == END)
    }

    /**
     * sanityCheckFilesInfo — 아는 속성만, 한 번씩, 적힌 크기에서 정확히 끝나는 것만 받는다.
     * 속성 번호를 Commons Compress 는 1바이트로, 7-Zip 은 여러 바이트 수로 읽는다. `80 11` 을 한쪽은 모르는 속성으로 건너뛰고 다른 쪽은
     * 이름 목록으로 읽어, 검사한 이름과 다른 이름으로 풀리는 파일을 만들 수 있었다
     */
    private fun files(h: ByteBuffer) {
        val n = count(h)
        val seen = HashSet<Int>()
        var empty = -1
        while (true) {
            val type = u8(h)
            if (type == END) return
            val size = size(h)
            val end = h.position() + size.toInt()
            need(type == DUMMY || seen.add(type))
            when (type) {
                EMPTY_STREAM -> {
                    empty = bits(h, n).count { it }
                }

                EMPTY_FILE, ANTI -> {
                    need(empty >= 0)
                    bits(h, empty)
                }

                NAMES -> {
                    need(size >= 1 && u8(h) == 0)
                    skip(h, size - 1)
                }

                CREATED, ACCESSED, MODIFIED -> {
                    values(h, n, 8)
                }

                ATTRIBUTES -> {
                    values(h, n, 4)
                }

                DUMMY -> {
                    skip(h, size)
                }

                else -> {
                    throw IOException("7z")
                }
            }
            need(h.position() == end)
        }
    }

    /** 항목마다의 값(시각 · 속성) — 있음 표시, 바깥 표시 0, 값 */
    private fun values(
        h: ByteBuffer,
        n: Int,
        width: Long,
    ) {
        val defined = allOrBits(h, n).count { it }
        need(u8(h) == 0)
        skip(h, width * defined)
    }

    private class Coder(
        val id: ByteArray,
        val simple: Boolean,
        val props: ByteArray?,
    ) {
        /** 7-Zip 은 식별자를 수로 읽는다 — 앞에 0 을 붙인 `00 06 F1 07 01` 도 AES 다 */
        val aes = id.dropWhile { it == 0.toByte() }.toByteArray().contentEquals(AES)
    }

    private class Folder(
        val coders: List<Coder>,
        val outStreams: Int,
    ) {
        var unpackSizes = LongArray(0)
        var hasCrc = false
    }

    private class Streams(
        fileSize: Int,
    ) {
        /** 묶음 자료가 끝날 수 있는 가장 먼 자리 (서명 머리글 뒤 기준) */
        val limit = fileSize - SIGNATURE_HEADER_SIZE.toLong()
        var packPos = 0L
        var packSizes = LongArray(0)
        var packCount = 0
        val folders = ArrayList<Folder>()
        var inStreams = 0L
        var outStreams = 0L
        var coders = 0L
    }

    /** sanityCheckStreamsInfo */
    private fun streams(
        h: ByteBuffer,
        s: Streams,
    ) {
        var nid = u8(h)
        if (nid == PACK_INFO) {
            packInfo(h, s)
            nid = u8(h)
        }
        if (nid == UNPACK_INFO) {
            unpackInfo(h, s)
            nid = u8(h)
        }
        if (nid == SUBSTREAMS_INFO) {
            subStreams(h, s)
            nid = u8(h)
        }
        need(nid == END)
    }

    /** sanityCheckPackInfo — 묶음 위치 · 크기가 파일 안 */
    private fun packInfo(
        h: ByteBuffer,
        s: Streams,
    ) {
        val limit = s.limit
        s.packPos = uint64(h)
        need(s.packPos in 0..limit)
        s.packCount = count(h)
        var nid = u8(h)
        if (nid == SIZE) {
            var total = s.packPos
            s.packSizes =
                LongArray(s.packCount) {
                    uint64(h).also {
                        total += it
                        need(it >= 0 && total in 0..limit)
                    }
                }
            nid = u8(h)
        }
        if (nid == CRC) {
            skip(h, 4L * allOrBits(h, s.packCount).count { it })
            nid = u8(h)
        }
        need(nid == END)
    }

    /** sanityCheckUnpackInfo */
    private fun unpackInfo(
        h: ByteBuffer,
        s: Streams,
    ) {
        need(u8(h) == FOLDER)
        val n = count(h)
        need(u8(h) == 0)
        repeat(n) { s.folders += folder(h, s) }
        need(s.inStreams - (s.outStreams - n) >= s.packCount)
        need(u8(h) == CODERS_UNPACK_SIZE)
        for (f in s.folders) f.unpackSizes = LongArray(f.outStreams) { uint64(h).also { need(it >= 0) } }
        var nid = u8(h)
        if (nid == CRC) {
            val has = allOrBits(h, n)
            s.folders.forEachIndexed { i, f -> f.hasCrc = has[i] }
            skip(h, 4L * has.count { it })
            nid = u8(h)
        }
        need(nid == END)
    }

    /** sanityCheckFolder — 단계 · 입출력 수를 폴더마다 [MAX_FOLDER_STREAMS], 전체 합계를 [MAX_COUNT] 로 묶는다 */
    private fun folder(
        h: ByteBuffer,
        s: Streams,
    ): Folder {
        val n = count(h)
        need(n in 1..MAX_FOLDER_STREAMS)
        // 입출력 0개짜리 단계는 입출력 합계에 잡히지 않으므로 단계 수 합계를 단계 객체를 만들기 전에 묶는다
        s.coders += n
        need(s.coders <= MAX_COUNT)
        var ins = 0L
        var outs = 0L
        val coders =
            List(n) {
                val bits = u8(h)
                val id = ByteArray(bits and ID_SIZE).also { get(h, it) }
                val simple = bits and NOT_SIMPLE == 0
                need(bits and ALTERNATIVES == 0)
                if (simple) {
                    ins++
                    outs++
                } else {
                    ins += count(h)
                    outs += count(h)
                }
                val props = if (bits and HAS_PROPS != 0) ByteArray(size(h).toInt()).also { get(h, it) } else null
                Coder(id, simple, props)
            }
        need(ins <= MAX_FOLDER_STREAMS && outs in 1..MAX_FOLDER_STREAMS)
        s.inStreams += ins
        s.outStreams += outs
        need(s.inStreams <= MAX_COUNT && s.outStreams <= MAX_COUNT)
        val bindPairs = outs - 1
        need(ins >= bindPairs)
        repeat(bindPairs.toInt()) {
            need(uint64(h) in 0 until ins)
            need(uint64(h) in 0 until outs)
        }
        val packed = ins - bindPairs
        if (packed != 1L) repeat(packed.toInt()) { need(uint64(h) in 0 until ins) }
        return Folder(coders, outs.toInt())
    }

    /**
     * sanityCheckSubStreamsInfo — Commons Compress 는 CRC 개수를 확인할 때(sanityCheckSubStreamsInfo)와 읽을 때(readSubStreamsInfo) 다르게 센다.
     * 확인할 때는 하위 묶음이 1개인 폴더에서만 폴더 번호를 올린다. 두 값이 다르면 확인한 자리와 다른 자리를 읽어, 확인하지 않은 크기만큼
     * 메모리를 잡는다(271바이트 파일이 2GB). 그래서 두 값이 같은 것만 받는다
     */
    private fun subStreams(
        h: ByteBuffer,
        s: Streams,
    ) {
        var nid = u8(h)
        val per = ArrayList<Int>()
        if (nid == NUM_UNPACK_STREAM) {
            var total = 0L
            repeat(s.folders.size) {
                per += count(h)
                total += per.last()
                need(total <= MAX_COUNT)
            }
            nid = u8(h)
        }
        if (nid == SIZE) {
            for (k in per) repeat(maxOf(0, k - 1)) { need(uint64(h) >= 0) }
            nid = u8(h)
        }
        var digests = 0
        if (per.isEmpty()) {
            digests = s.folders.count { !it.hasCrc }
        } else {
            var i = 0
            var checked = 0
            per.forEachIndexed { at, k ->
                if (k != 1 || !s.folders[at].hasCrc) digests += k
                if (k != 1 || !s.folders[i++].hasCrc) checked += k
            }
            need(digests == checked)
        }
        if (nid == CRC) {
            skip(h, 4L * allOrBits(h, digests).count { it })
            nid = u8(h)
        }
        need(nid == END)
    }

    /** readAllOrBits — [n] 은 [count] 로 묶인 값만 넘긴다 */
    private fun allOrBits(
        h: ByteBuffer,
        n: Int,
    ): BooleanArray {
        if (u8(h) != 0) return BooleanArray(n) { true }
        return bits(h, n)
    }

    /** readBits */
    private fun bits(
        h: ByteBuffer,
        n: Int,
    ): BooleanArray {
        var cache = 0
        return BooleanArray(n) { i ->
            if (i % 8 == 0) cache = u8(h)
            cache and (0x80 ushr (i % 8)) != 0
        }
    }

    /** readUint64 — 첫 바이트의 앞 비트 수만큼 바이트가 이어진다 */
    private fun uint64(h: ByteBuffer): Long {
        val first = u8(h).toLong()
        var mask = 0x80
        var value = 0L
        for (i in 0 until 8) {
            if (first and mask.toLong() == 0L) return value or ((first and (mask - 1).toLong()) shl (8 * i))
            value = value or (u8(h).toLong() shl (8 * i))
            mask = mask ushr 1
        }
        return value
    }

    /** 개수 칸 — 0 ~ [MAX_COUNT] */
    private fun count(h: ByteBuffer): Int = uint64(h).also { need(it in 0..MAX_COUNT) }.toInt()

    /** 길이 칸 — 남은 바이트 안 */
    private fun size(h: ByteBuffer): Long = uint64(h).also { need(it in 0..h.remaining()) }

    private fun skip(
        h: ByteBuffer,
        n: Long,
    ) {
        need(n <= h.remaining())
        h.position(h.position() + n.toInt())
    }

    private fun get(
        h: ByteBuffer,
        to: ByteArray,
    ) {
        if (h.remaining() < to.size) throw EOFException("7z")
        h.get(to)
    }

    private fun u8(h: ByteBuffer): Int {
        if (!h.hasRemaining()) throw EOFException("7z")
        return h.get().toInt() and BYTE
    }

    private fun crc(
        raw: ByteArray,
        at: Int,
        length: Int,
    ): Long = CRC32().apply { update(raw, at, length) }.value

    private fun need(ok: Boolean) {
        if (!ok) throw IOException("7z")
    }

    private val SIGNATURE = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
    private val LZMA = byteArrayOf(3, 1, 1)
    private val LZMA2 = byteArrayOf(0x21)
    private val AES = byteArrayOf(6, 0xF1.toByte(), 7, 1)

    private const val SIGNATURE_HEADER_SIZE = 32
    private const val VERSION_MAJOR = 6
    private const val START_CRC = 8
    private const val START_HEADER = 12
    private const val START_HEADER_SIZE = 20
    private const val U32 = 0xFFFFFFFFL
    private const val BYTE = 0xFF
    private const val LZMA_PROPS = 5
    private const val LZMA2_DICT_BITS_MAX = 40
    private const val LZMA2_DICT_SHIFT = 11
    private const val ID_SIZE = 0x0F
    private const val NOT_SIMPLE = 0x10
    private const val HAS_PROPS = 0x20
    private const val ALTERNATIVES = 0x80

    // NID (7zFormat.txt · Commons Compress NID)
    private const val END = 0x00
    private const val HEADER = 0x01
    private const val ARCHIVE_PROPERTIES = 0x02
    private const val ADDITIONAL_STREAMS_INFO = 0x03
    private const val MAIN_STREAMS_INFO = 0x04
    private const val FILES_INFO = 0x05
    private const val PACK_INFO = 0x06
    private const val UNPACK_INFO = 0x07
    private const val SUBSTREAMS_INFO = 0x08
    private const val SIZE = 0x09
    private const val CRC = 0x0A
    private const val FOLDER = 0x0B
    private const val CODERS_UNPACK_SIZE = 0x0C
    private const val NUM_UNPACK_STREAM = 0x0D
    private const val EMPTY_STREAM = 0x0E
    private const val EMPTY_FILE = 0x0F
    private const val ANTI = 0x10
    private const val NAMES = 0x11
    private const val CREATED = 0x12
    private const val ACCESSED = 0x13
    private const val MODIFIED = 0x14
    private const val ATTRIBUTES = 0x15
    private const val ENCODED_HEADER = 0x17
    private const val DUMMY = 0x19
}
