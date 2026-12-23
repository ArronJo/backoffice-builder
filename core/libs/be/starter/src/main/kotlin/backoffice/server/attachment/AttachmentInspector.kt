package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.tika.Tika
import org.springframework.stereotype.Component
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.CharBuffer
import java.util.concurrent.Semaphore
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory

/**
 * 업로드 파일의 내용 검사 (docs/21. 파일 저장.md §4 · §5). 확장자와 브라우저가 보낸 형식은 믿지 않고 내용으로 판별한다.
 * 평문은 메모리에서만 다룬다 — ImageIO 의 디스크 캐시를 끈다 (§3-4).
 */
@Component
class AttachmentInspector {
    data class Checked(
        val bytes: ByteArray,
        val mime: String,
    )

    private val tika = Tika()
    private val imageSlot = Semaphore(1)

    /** PDF 해석은 문서 전체를 메모리에 펼친다 — 한 번에 하나만 (그림과 같은 이유) */
    private val pdfSlot = Semaphore(1)

    init {
        ImageIO.setUseCache(false)
    }

    /** [allowed] 는 시스템 설정에서 켠 형식 (§4-8) — 목록 밖 · 꺼진 형식은 거절한다 */
    fun inspect(
        name: String,
        raw: ByteArray,
        allowed: Set<UploadType> = UploadType.entries.filterTo(LinkedHashSet()) { it.defaultOn },
    ): Checked {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext == "eml" && UploadType.ZIP in allowed) throw ApiException.invalid("메일 파일(.eml)은 zip 으로 압축해 올리세요.")
        val type = UploadType.ofExt(ext)?.takeIf { it in allowed } ?: throw notAllowed(allowed)
        if ((type.group == UploadType.Group.OFFICE || type.group == UploadType.Group.TEXT) && SealedDocument.isDrm(raw)) {
            // 글자로 여는 프로그램은 앞의 표시도 글자로 읽는다 — 수식 검사는 그대로 거친다
            if (type == UploadType.CSV) CsvScan.check(SealedDocument.plainText(raw))
            return Checked(raw, type.mime)
        }
        val detected = tika.detect(raw).substringBefore(';').trim()
        return when (type) {
            UploadType.JPEG -> image(raw, detected, JPEG, "jpeg")
            UploadType.PNG -> image(raw, detected, PNG, "png")
            UploadType.PDF -> pdf(raw, detected)
            UploadType.XLSX, UploadType.DOCX, UploadType.PPTX -> office(type.key, raw, detected)
            UploadType.GIF -> picture(raw, detected, type, "gif")
            UploadType.BMP -> picture(raw, detected, type, "bmp")
            UploadType.HWP -> hwp(raw, detected)
            UploadType.HWPX -> hwpx(raw, detected)
            UploadType.ZIP -> archive(raw, detected, type, ArchiveScan::zip)
            UploadType.TAR -> archive(raw, detected, type, ArchiveScan::tar)
            UploadType.SEVEN_Z -> archive(raw, detected, type, ArchiveScan::sevenZ)
            else -> if (type.check == UploadType.Check.TEXT) text(raw, detected, type) else typed(raw, detected, type)
        }
    }

    /** 형식만 확인 — 내용 판별 결과가 그 형식이어야 한다 (§4-8) */
    private fun typed(
        raw: ByteArray,
        detected: String,
        type: UploadType,
    ): Checked {
        if (detected !in type.detected) throw mismatch()
        return Checked(raw, type.mime)
    }

    /** 글자 파일 — 판별 결과가 text/ 이고 0 바이트가 없다. 내려받기만 한다 (§4-8) */
    private fun text(
        raw: ByteArray,
        detected: String,
        type: UploadType,
    ): Checked {
        if (!detected.startsWith("text/") || raw.any { it == ZERO }) throw ApiException.invalid("글자 파일이 아닙니다.")
        if (type == UploadType.CSV) CsvScan.check(raw)
        return Checked(raw, type.mime)
    }

    /** GIF · BMP — 그림으로 열리는지(머리글의 크기 상한 포함) 확인하고 원본을 둔다. 화면에 펼치지 않고 내려받기만 한다 (§4-8) */
    private fun picture(
        raw: ByteArray,
        detected: String,
        type: UploadType,
        format: String,
    ): Checked {
        if (detected !in type.detected) throw mismatch()
        SlotDeadline.queue(imageSlot)
        try {
            decode(raw, format)
        } catch (_: IOException) {
            throw ApiException.invalid("이미지를 읽을 수 없습니다.")
        } catch (_: IndexOutOfBoundsException) {
            throw ApiException.invalid("이미지를 읽을 수 없습니다.")
        } finally {
            imageSlot.release()
        }
        return Checked(raw, type.mime)
    }

    /** 한글(HWP 5) — OLE 문서이고 `FileHeader` 의 서명 글자가 있어야 한다. 안의 스크립트는 보지 못한다 (§4-8) */
    private fun hwp(
        raw: ByteArray,
        detected: String,
    ): Checked {
        if (detected !in UploadType.HWP.detected || indexOf(raw, HWP_SIGNATURE) < 0) throw mismatch()
        return Checked(raw, UploadType.HWP.mime)
    }

    /** 한글(HWPX) — 빈틈 없는 zip 이고 첫 항목 `mimetype` 의 값이 `application/hwp+zip` 이어야 한다 (§4-8) */
    private fun hwpx(
        raw: ByteArray,
        detected: String,
    ): Checked {
        if (detected !in UploadType.HWPX.detected) throw mismatch()
        val ok =
            try {
                val first = ZipLayout.entries(raw, AttachmentLimits.MAX_OFFICE_ENTRIES)?.firstOrNull()
                first?.name == "mimetype" && ZipLayout.open(raw, first).use { String(it.readNBytes(HWPX_MIME.length + 1), Charsets.US_ASCII) } == HWPX_MIME
            } catch (_: IOException) {
                false
            } catch (_: IndexOutOfBoundsException) {
                false
            }
        if (!ok) throw mismatch()
        return Checked(raw, UploadType.HWPX.mime)
    }

    /** 압축 · 메일 — 형식을 확인하고 안의 이름 목록을 검사한다 (§4-9) */
    private fun archive(
        raw: ByteArray,
        detected: String,
        type: UploadType,
        scan: (ByteArray) -> Unit,
    ): Checked {
        if (detected !in type.detected) throw mismatch()
        scan(raw)
        return Checked(raw, type.mime)
    }

    private fun notAllowed(allowed: Set<UploadType>) =
        ApiException.invalid(
            if (allowed.isEmpty()) {
                "지금은 파일을 올릴 수 없습니다. 올릴 수 있는 형식이 없습니다."
            } else {
                "올릴 수 없는 파일 형식입니다. ${allowed.flatMap { it.exts }.joinToString(" · ")} 만 올릴 수 있습니다."
            },
        )

    private fun indexOf(
        raw: ByteArray,
        needle: ByteArray,
    ): Int {
        outer@ for (i in 0..raw.size - needle.size) {
            for (j in needle.indices) if (raw[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun pdf(
        raw: ByteArray,
        detected: String,
    ): Checked {
        if (detected != PDF) throw mismatch()
        // 두 검사를 모두 통과해야 받는다 — 바이트 검사(PdfScan)는 가볍고, 해석기 검사(PdfStructure)는 표기로 숨긴 개체를 막는다 (§4-2-1 · §4-2-2).
        // 보관하는 것은 PDFBox 가 다시 저장한 결과물이다 — 검사기와 뷰어가 같은 파일을 다르게 읽는 틈을 없앤다. 결과물도 두 검사를 다시 거친다 (§4-2-3)
        PdfScan.check(raw)
        SlotDeadline.queue(pdfSlot)
        try {
            val clean = PdfStructure.rewrite(raw)
            PdfScan.check(clean)
            PdfStructure.check(clean)
            return Checked(clean, PDF)
        } finally {
            pdfSlot.release()
        }
    }

    private fun image(
        raw: ByteArray,
        detected: String,
        mime: String,
        format: String,
    ): Checked {
        if (detected != mime) throw mismatch()
        if (format == "jpeg" && jpegScans(raw) > AttachmentLimits.MAX_JPEG_SCANS) throw ApiException.invalid("이미지를 읽을 수 없습니다.")
        SlotDeadline.queue(imageSlot)
        try {
            val decoded = decode(raw, format)
            return Checked(encode(decoded, format), mime)
        } catch (_: IOException) {
            throw ApiException.invalid("이미지를 읽을 수 없습니다.")
        } finally {
            imageSlot.release()
        }
    }

    /**
     * JPEG 의 스캔(SOS, FF DA) 수 — 점진적 JPEG 은 스캔마다 그림 전체를 다시 풀어 스캔 수만큼 시간이 걸린다. 압축된 자료 안의 FF 는
     * FF 00 으로 적히므로 FF DA 는 표시로만 나온다 (보안 스캔, 2026-12-11)
     */
    private fun jpegScans(raw: ByteArray): Int {
        var n = 0
        for (i in 0 until raw.size - 1) if (raw[i] == JPEG_MARK && raw[i + 1] == JPEG_SOS) n++
        return n
    }

    /** 픽셀을 풀기 전에 머리글의 크기로 판정한다 (§5-4) */
    private fun decode(
        raw: ByteArray,
        format: String,
    ): BufferedImage {
        val reader = ImageIO.getImageReadersByFormatName(format).next()
        try {
            MemoryCacheImageInputStream(ByteArrayInputStream(raw)).use { input ->
                reader.setInput(input, true, true)
                val pixels = reader.getWidth(0).toLong() * reader.getHeight(0)
                // 화소 수만 보면 모자라다 — 16비트 4채널은 화소당 8바이트라 같은 화소 수에 메모리를 두 배 쓴다. 풀었을 때의 바이트로도 막는다
                val bytesPerPixel =
                    reader
                        .getRawImageType(0)
                        ?.sampleModel
                        ?.sampleSize
                        ?.sumOf { (it + BITS_PER_BYTE - 1) / BITS_PER_BYTE } ?: BYTES_PER_PIXEL
                if (pixels > AttachmentLimits.MAX_PIXELS || pixels * bytesPerPixel > AttachmentLimits.MAX_PIXELS * BYTES_PER_PIXEL) {
                    throw ApiException.invalid("이미지가 너무 큽니다. 4,000만 화소까지 올릴 수 있습니다.")
                }
                return reader.read(0)
            }
        } finally {
            reader.dispose()
        }
    }

    /** 다시 만들어 위치 정보(EXIF)와 숨긴 데이터를 없앤다 (§4-1) */
    private fun encode(
        image: BufferedImage,
        format: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (format == "png") {
            ImageIO.write(image, format, out)
            return out.toByteArray()
        }
        val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        g.drawImage(image, 0, 0, Color.WHITE, null)
        g.dispose()
        val writer = ImageIO.getImageWritersByFormatName(format).next()
        try {
            MemoryCacheImageOutputStream(out).use { target ->
                writer.output = target
                val param = writer.defaultWriteParam
                param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                param.compressionQuality = JPEG_QUALITY
                writer.write(null, IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }

    private fun office(
        ext: String,
        raw: ByteArray,
        detected: String,
    ): Checked {
        if (SealedDocument.isEncryptedOffice(raw)) return Checked(raw, OFFICE.getValue(ext).mime)
        if (detected !in ZIP_LIKE && detected != OFFICE.getValue(ext).mime) throw mismatch()
        try {
            scanOffice(raw, OFFICE.getValue(ext), Budget())
        } catch (_: IOException) {
            throw ApiException.invalid("문서를 읽을 수 없습니다.")
        }
        return Checked(raw, OFFICE.getValue(ext).mime)
    }

    /**
     * 압축을 실제로 풀며 센다 — 머리글의 크기는 믿지 않는다 (§4-6 · §5-5 ~ §5-7).
     * 항목은 [ZipLayout] 이 중앙 디렉터리로 찾는다 — Office 를 비롯한 프로그램이 여는 것과 같은 항목을 검사한다
     */
    private fun scanOffice(
        raw: ByteArray,
        mainType: OfficeType,
        budget: Budget,
    ) {
        val entries = ZipLayout.entries(raw, AttachmentLimits.MAX_OFFICE_ENTRIES) ?: throw tooComplex()
        var mainFound = false
        val links = HashMap<String, Set<String>>()
        val objects = HashSet<String>()
        val buffer = ByteArray(BUFFER_BYTES)
        for (entry in entries) {
            val path = entry.name.lowercase()
            if (path.endsWith("vbaproject.bin")) throw OfficeObjects.rejected()
            val keep = path == CONTENT_TYPES || path.endsWith(".rels")
            val xml = ByteArrayOutputStream()
            val head = ByteArray(SNIFF_BYTES)
            var size = 0L
            ZipLayout.read(raw, entry, buffer) { n ->
                if (size < SNIFF_BYTES) System.arraycopy(buffer, 0, head, size.toInt(), minOf(n, SNIFF_BYTES - size.toInt()))
                size += n
                budget.used += n
                if (budget.used > AttachmentLimits.MAX_OFFICE_BYTES) throw tooComplex()
                if (keep) {
                    if (size > MAX_XML_BYTES) throw tooComplex()
                    xml.write(buffer, 0, n)
                }
            }
            if (size > RATIO_FLOOR_BYTES && entry.compressedSize > 0 && size / entry.compressedSize > AttachmentLimits.MAX_OFFICE_RATIO) throw tooComplex()
            if (path == CONTENT_TYPES) mainFound = hasMainType(parse(xml.toByteArray()), mainType)
            if ("/embeddings/" in "/$path" && (size > 0 || !path.endsWith("/"))) objects += path
            if (path.endsWith(".rels")) {
                val part = OfficeLinks.partOf(path)
                val ids = rejectRelations(parse(xml.toByteArray()), part, objects)
                if (ids.isNotEmpty()) links[part] = ids
            }
            if (mainType.fields && looksXml(head, minOf(size, SNIFF_BYTES.toLong()).toInt())) scan(raw, entry, FieldScan())
        }
        if (!mainFound) throw mismatch()
        // 링크를 쓰는 부품 — 위에서 크기 상한을 모두 확인한 뒤에 읽는다. 부품이 없으면 어디에 쓰는지 알 수 없어 거절한다
        for ((part, ids) in links) {
            val entry = entries.find { it.name.lowercase() == part } ?: throw OfficeLinks.external()
            scan(raw, entry, OfficeLinks.Scan(ids))
        }
        checkObjects(raw, entries, objects, budget)
    }

    /** 문서에 넣은 개체 — 오피스 문서면 바깥 문서와 같은 검사를 한 번 더 하고(크기 상한은 함께 쓴다), 아니면 아는 종류의 OLE 개체만 받는다 */
    private fun checkObjects(
        raw: ByteArray,
        entries: List<ZipLayout.Entry>,
        objects: Set<String>,
        budget: Budget,
    ) {
        for (path in objects) {
            val entry = entries.find { it.name.lowercase() == path } ?: throw OfficeObjects.rejected()
            // 메모리에 올리는 양은 파일 하나의 상한까지
            val data = ZipLayout.open(raw, entry).use { it.readNBytes(AttachmentLimits.MAX_FILE_BYTES.toInt() + 1) }
            if (data.size > AttachmentLimits.MAX_FILE_BYTES) throw tooComplex()
            val type = OFFICE[path.substringAfterLast('.')]
            if (type == null) {
                OfficeObjects.checkOle(data)
            } else if (!SealedDocument.isDrm(data) && !SealedDocument.isEncryptedOffice(data)) {
                if (++budget.depth > MAX_OBJECT_DEPTH) throw tooComplex()
                scanOffice(data, type, budget)
                budget.depth--
            }
        }
    }

    /**
     * `[Content_Types].xml` — 부품의 역할은 파일 이름이 아니라 여기의 형식이 정한다(이름은 마음대로 지을 수 있다).
     * ① 매크로 · ActiveX 형식이 하나도 없다 ② 본문 형식(`…main+xml`)은 확장자의 형식 하나뿐이고, 본문 자리의 부품에 붙어 있다
     */
    private fun hasMainType(
        doc: Document,
        main: OfficeType,
    ): Boolean {
        var found = false
        for (tag in listOf("Default", "Override")) {
            val nodes = doc.getElementsByTagNameNS("*", tag)
            for (i in 0 until nodes.length) {
                val attrs = nodes.item(i).attributes
                val type =
                    attrs
                        ?.getNamedItem("ContentType")
                        ?.nodeValue
                        ?.trim()
                        ?.lowercase() ?: continue
                if (ACTIVE_TYPES.any { it in type }) throw OfficeObjects.rejected()
                if (LINK_TYPE in type || EXTERNAL_DATA_TYPES.any { it in type }) throw OfficeLinks.external()
                if (FOREIGN_TYPES.any { type.startsWith(it) }) throw ApiException.invalid("다른 형식의 문서를 품은 문서는 올릴 수 없습니다.")
                if (!type.endsWith("main+xml")) continue
                val part = attrs.getNamedItem("PartName")?.nodeValue?.trim()
                if (tag != "Override" || type != main.main.lowercase() || !part.equals(main.part, ignoreCase = true)) throw mismatch()
                found = true
            }
        }
        return found
    }

    /**
     * 관계 파일 — 바깥 주소를 부르는 연결과, 매크로 · ActiveX 를 가리키는 관계를 거절한다.
     * 넣은 개체를 가리키는 관계는 대상 경로를 [objects] 에 담는다 — 폴더 이름과 상관없이 [checkObjects] 가 검사한다.
     * @return 웹 · 메일 링크의 관계 번호 — 클릭하는 자리에만 쓰였는지는 [OfficeLinks.Scan] 이 본다
     */
    private fun rejectRelations(
        doc: Document,
        part: String,
        objects: MutableSet<String>,
    ): Set<String> {
        val links = HashSet<String>()
        val rels = doc.getElementsByTagNameNS("*", "Relationship")
        for (i in 0 until rels.length) {
            val rel = rels.item(i) as Element
            val attrs = rel.attributes
            if (attrs
                    ?.getNamedItem("TargetMode")
                    ?.nodeValue
                    ?.trim()
                    .equals("External", ignoreCase = true)
            ) {
                if (!OfficeLinks.isWeb(rel)) throw OfficeLinks.external()
                links += rel.getAttribute("Id").trim()
            }
            val type =
                attrs
                    ?.getNamedItem("Type")
                    ?.nodeValue
                    ?.trim()
                    ?.lowercase()
                    .orEmpty()
            if (type.endsWith("/$LINK_TYPE") || EXTERNAL_DATA_RELATIONS.any { type.endsWith(it) }) throw OfficeLinks.external()
            if (type.endsWith("/afchunk")) throw ApiException.invalid("다른 형식의 문서를 품은 문서는 올릴 수 없습니다.")
            if (OfficeObjects.isObject(type)) {
                objects += OfficeObjects.target(part, rel.getAttribute("Target"))
            } else if (ACTIVE_RELATIONS.any { type.endsWith(it) } || ACTIVE_TYPES.any { it in type } || "oleobject" in type) {
                throw OfficeObjects.rejected()
            }
        }
        return links
    }

    /**
     * XML 로 보이는가 — 부품의 역할은 이름이 아니라 내용 · 형식이 정하므로(머리글 · 바닥글 · 각주도 본문과 같은 XML) 이름으로 고르지 않는다.
     * BOM · 앞 공백 뒤에 `<` 와 이름 첫 글자(? ! 포함)가 오거나, BOM 없는 UTF-16 꼴이다.
     * `<` 뒤 바이트가 0xC0 이상이면 UTF-8 여러 바이트 글자의 첫 바이트다 — `×`(0xD7) · `÷`(0xF7) 처럼 Latin-1 로 글자가 아닌 값도 받는다
     */
    private fun looksXml(
        head: ByteArray,
        length: Int,
    ): Boolean {
        fun b(i: Int) = if (i < length) head[i].toInt() and BYTE else -1
        if ((b(0) == 0xFF && b(1) == 0xFE) || (b(0) == 0xFE && b(1) == 0xFF)) return true
        if ((b(0) == '<'.code && b(1) == 0) || (b(0) == 0 && b(1) == '<'.code)) return true
        var at = if (b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF) 3 else 0
        while (at < length && b(at).toChar().isWhitespace()) at++
        if (at >= length) return length == SNIFF_BYTES
        val next = b(at + 1)
        return b(at) == '<'.code && (next == -1 || next >= UTF8_LEAD || next.toChar().isLetter() || next.toChar() in "?!_:")
    }

    /** 부품 하나를 흐름으로 읽으며 [handler] 로 검사한다 — 큰 본문도 메모리에 펼치지 않는다 */
    private fun scan(
        raw: ByteArray,
        entry: ZipLayout.Entry,
        handler: DefaultHandler,
    ) {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        // DOCTYPE 이 있는 부품은 거절한다 — 안쪽 엔티티를 겹쳐 펼치면 작은 부품 하나로 CPU 를 오래 쓴다 (관계 파일의 [parse] 와 같다)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        try {
            ZipLayout.open(raw, entry).use { factory.newSAXParser().apply { setProperty(MAX_DEPTH_KEY, MAX_DEPTH) }.parse(it, handler) }
        } catch (_: org.xml.sax.SAXException) {
            throw ApiException.invalid("문서를 읽을 수 없습니다.")
        }
    }

    /**
     * 필드 코드 검사 — 관계 파일 없이 본문 안에서 다른 프로그램을 부르는 DDE · DDEAUTO 필드를 거절한다 (§4-6).
     * 필드 코드는 여러 조각(`instrText`)으로 나뉘어 적힐 수 있어 필드 경계(`fldChar`)까지 이어 붙여, Word 가 읽는 대로 다시 짠다 (보안 스캔, 2026-12-11 · 2026-12-21).
     * - 필드는 `fldChar` 의 begin · separate · end 로 겹칠 수 있다. 바깥 필드의 이름이 정해지기 전에 안쪽 필드가 오면 거절한다([unknown])
     *   — `QUOTE 68 68 69 65 85 84 79` 처럼 안쪽 필드로 `DDEAUTO` 를 만들어 내는 꼴을 잡는다. `fldSimple` 도 필드 하나로 본다
     * - 필드 요소(`fldChar` · `instrText` · `fldSimple`)는 WordprocessingML 이름공간에서만 받는다. 다른 이름공간의 같은 이름은 거절한다
     * - 아무것도 건너뛰지 않고 한 번에 다 읽는다. WordprocessingML 이 아닌 요소는 Word 가 버리거나(`mc:Ignorable` · 고르지 않은
     *   `mc:AlternateContent` 갈래) 풀어 넣을(`mc:ProcessContent`) 수 있는 구역으로 본다. 구역을 버리든 넣든 필드 코드가 같아야 하므로
     *   구역 안에서는 ① 구역 밖에서 연 필드를 넘기거나(separate) 닫지(end) 못하고 ② 구역 안에서 연 필드는 구역 안에서 닫아야 하며
     *   ③ 바깥 필드가 코드를 읽는 중이면 글자를 둘 수 없다. 구역 안에서 열고 닫는 필드(글상자 속 PAGE 등)는 받는다
     */
    private class FieldScan : DefaultHandler() {
        /** 모으는 필드 코드 — 필드 종류는 첫 낱말이라 공백을 뺀 앞 몇 글자([all] · [live])를 따로 둔다 */
        private class Buf {
            val text = StringBuilder()

            /** 코드 자리의 모든 글자로 읽은 앞머리와, 지운 글자 · 본문 글자를 뺀 `instrText` 만으로 읽은 앞머리 — 어느 쪽으로 읽어도 걸리게 */
            val all = StringBuilder()
            val live = StringBuilder()

            /** [live] 가 비었을 때 안쪽 필드가 왔다 */
            var orphan = false
        }

        private class Field(
            val simple: Boolean = false,
        ) {
            val code = Buf()
            var inResult = false
        }

        /** 구역에 들어설 때 열려 있던 필드 수와, 그 가운데 코드를 읽는 중인 것이 있었는가 */
        private class Region(
            val depth: Int,
            val outerCode: Boolean,
        )

        private val fields = ArrayDeque<Field>()
        private val regions = ArrayDeque<Region>()

        /** 필드 표시(fldChar) 밖에 놓인 instrText — 필드 경계까지 이어 붙여 필드 코드로 본다 */
        private var loose = Buf()
        private var instr = 0

        /** 지금 요소가 지운 글자(`delInstrText`)가 아닌 `instrText` 인가 */
        private var live = false
        private var text = 0

        override fun resolveEntity(
            publicId: String?,
            systemId: String?,
        ) = InputSource(ByteArrayInputStream(ByteArray(0)))

        override fun startElement(
            uri: String?,
            localName: String,
            qName: String?,
            attributes: Attributes,
        ) {
            if (localName in MAIL_MERGE && uri.orEmpty().contains("wordprocessingml")) throw ApiException.invalid("외부 자료에 연결하는 편지 병합 문서는 올릴 수 없습니다.")
            if (uri != W) {
                if (localName in FIELD_PARTS) throw unreadable()
                regions.addLast(Region(fields.size, fields.any { !it.inResult }))
                return
            }
            when (localName) {
                "instrText", "delInstrText" -> {
                    instr++
                    live = localName == "instrText"
                }

                // 글꼴의 글자 번호로 적은 글자 — 무슨 글자인지 알 수 없으므로 안쪽 필드와 같이 본다
                "sym" -> {
                    fields.lastOrNull()?.takeIf { !it.inResult }?.let { unknown(it.code) }
                }

                "t", "delText" -> {
                    text++
                }

                "fldChar" -> {
                    fldChar(attributes.getValue(W, "fldCharType"))
                }

                "fldSimple" -> {
                    val field = open(simple = true)
                    append(field.code, attributes.getValue(W, "instr").orEmpty(), true)
                    field.inResult = true
                }
            }
        }

        override fun endElement(
            uri: String?,
            localName: String,
            qName: String?,
        ) {
            if (uri != W) {
                if (regions.removeLast().depth != fields.size) throw unreadable()
                return
            }
            when (localName) {
                "instrText", "delInstrText" -> if (instr > 0) instr--
                "t", "delText" -> if (text > 0) text--
                "fldSimple" -> if (fields.lastOrNull()?.simple == true) close() else throw unreadable()
            }
        }

        override fun characters(
            ch: CharArray,
            start: Int,
            length: Int,
        ) {
            if (instr == 0 && text == 0) return
            val top = fields.lastOrNull()
            regions.lastOrNull()?.let { if (it.outerCode || (instr > 0 && top == null)) throw unreadable() }
            when {
                top != null -> if (!top.inResult) append(top.code, CharBuffer.wrap(ch, start, length), instr > 0 && live)
                instr > 0 -> append(loose, CharBuffer.wrap(ch, start, length), live)
            }
        }

        override fun endDocument() {
            while (fields.isNotEmpty()) check(fields.removeLast().code)
            check(loose)
        }

        private fun fldChar(type: String?) {
            val region = regions.lastOrNull()
            if (loose.text.isNotEmpty()) {
                // 구역을 버리면 이 경계가 사라져 구역 앞뒤의 instrText 가 하나로 이어진다
                if (region != null) throw unreadable()
                check(loose)
                loose = Buf()
            }
            when (type) {
                "begin" -> {
                    open()
                }

                "separate", "end" -> {
                    val top = fields.lastOrNull() ?: return
                    if (top.simple || (region != null && fields.size <= region.depth)) throw unreadable()
                    if (type == "end") close() else top.inResult = true
                }
            }
        }

        private fun open(simple: Boolean = false): Field {
            if (fields.size >= MAX_NESTING) throw unreadable()
            fields.lastOrNull()?.takeIf { !it.inResult }?.let { unknown(it.code) }
            return Field(simple).also(fields::addLast)
        }

        private fun close() = check(fields.removeLast().code)

        /**
         * 필드 코드 안에 값을 알 수 없는 것(안쪽 필드)이 온다 — 파일에 적힌 안쪽 결과는 올린 사람이 아무렇게나 적을 수 있고 Word 는 다시 계산한다.
         * 그래서 결과를 보지 않고, 앞머리가 아직 위험한 필드 이름의 앞부분일 수 있으면(비었거나 `INCLUDE` 처럼) 거절한다 (보안 점검 F9, 2026-12-22)
         */
        private fun unknown(code: Buf) {
            if (NAMES.any { it.startsWith(code.all) } || (code.live.isNotEmpty() && NAMES.any { it.startsWith(code.live) })) throw linked()
            if (code.live.isEmpty()) code.orphan = true
        }

        /** 상한까지만 모은다 — 넘으면 앞쪽을 보고 끝 몇 글자만 남긴다. 앞머리는 따로 모아 잘리지 않는다 */
        private fun append(
            to: Buf,
            more: CharSequence,
            live: Boolean,
        ) {
            head(to.all, more)
            if (live) {
                val empty = to.live.isEmpty()
                head(to.live, more)
                if (empty && to.orphan && to.live.isNotEmpty()) throw unreadable()
            }
            to.text.append(more)
            if (to.text.length <= MAX_CODE) return
            check(to)
            val tail = to.text.takeLast(KEEP).toString()
            to.text.setLength(0)
            to.text.append(tail)
        }

        /** 공백 · 제어 · 서식 글자를 뺀 앞머리 — Word 는 조각 앞뒤의 공백을 버리거나 `w:tab` 을 공백으로 넣어, 낱말이 어디서 끊기는지 여기서는 알 수 없다 (보안 점검 F7) */
        private fun head(
            to: StringBuilder,
            more: CharSequence,
        ) {
            var i = 0
            while (to.length < HEAD && i < more.length) {
                val c = more[i++]
                if (!c.isWhitespace() && !c.isISOControl() && c.category != CharCategory.FORMAT) to.append(c.uppercaseChar())
            }
        }

        private fun unreadable() = ApiException.invalid("문서를 읽을 수 없습니다.")

        private fun linked() = ApiException.invalid("다른 파일 · 주소의 내용을 불러오는 필드가 있는 문서는 올릴 수 없습니다.")

        private fun check(code: Buf) {
            val heads = listOf(code.all, code.live)
            if (heads.any { it.startsWith("DDE") } || DDE.containsMatchIn(code.text)) throw ApiException.invalid("다른 프로그램을 실행하는 필드(DDE)가 있는 문서는 올릴 수 없습니다.")
            if (heads.any { h -> NAMES.any(h::startsWith) }) throw linked()
        }

        private companion object {
            const val MAX_CODE = 65_536
            const val KEEP = 16
            const val MAX_NESTING = 64
            const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            val FIELD_PARTS = setOf("fldChar", "instrText", "delInstrText", "fldSimple")

            /** 열 때 다른 파일 · 주소를 읽어 오거나 프로그램을 부르는 필드. 이 이름으로 시작하는 다른 Word 필드는 없다 */
            val NAMES = listOf("INCLUDE", "IMPORT", "LINK", "DATABASE", "RD", "DDE") + listOf("INCLUDEPICTURE", "INCLUDETEXT", "DDEAUTO")

            /** 가장 긴 이름(INCLUDEPICTURE)의 글자 수 */
            const val HEAD = 14

            /** 편지 병합이 바깥 자료에 연결하는 자리 — 관계 파일 없이 주소를 바로 적을 수 있다 (보안 점검 F21) */
            val MAIL_MERGE = setOf("connectString", "query", "odso", "dataSource", "headerSource")
            val DDE = Regex("(?i)(^|[^\\p{L}\\p{N}_])DDE(AUTO)?(\$|[^\\p{L}\\p{N}_])")
        }
    }

    private fun parse(xml: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setAttribute(MAX_DEPTH_KEY, MAX_DEPTH)
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        return try {
            factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(InputSource(ByteArrayInputStream(xml)))
        } catch (_: org.xml.sax.SAXException) {
            throw ApiException.invalid("문서를 읽을 수 없습니다.")
        }
    }

    private fun mismatch() = ApiException.invalid("파일 내용이 확장자와 맞지 않습니다.")

    private fun tooComplex() = ApiException.invalid("문서의 압축을 풀면 너무 커서 올릴 수 없습니다.")

    /** 문서 하나를 푼 크기의 합 — 안에 넣은 문서까지 함께 센다 */
    private class Budget {
        var used = 0L
        var depth = 0
    }

    private data class OfficeType(
        val mime: String,
        val main: String,
        /** 본문 부품의 자리 */
        val part: String,
        /** 필드 코드가 있는 형식인가 — 워드 문서 */
        val fields: Boolean = false,
    )

    private companion object {
        /** XML 요소를 겹치는 깊이의 상한 — 해석기가 깊이마다 메모리를 잡는다. JDK 기본값에 기대지 않는다 (보안 점검 F8, 2026-12-22) */
        const val MAX_DEPTH_KEY = "jdk.xml.maxElementDepth"
        const val MAX_DEPTH = "1000"
        const val JPEG = "image/jpeg"
        const val PNG = "image/png"
        const val PDF = "application/pdf"
        const val ZERO: Byte = 0
        const val HWPX_MIME = "application/hwp+zip"
        val HWP_SIGNATURE = "HWP Document File".toByteArray(Charsets.US_ASCII)
        const val CONTENT_TYPES = "[content_types].xml"
        const val JPEG_QUALITY = 0.92f
        const val BUFFER_BYTES = 8192
        const val BITS_PER_BYTE = 8
        const val BYTE = 0xFF
        const val UTF8_LEAD = 0xC0
        const val SNIFF_BYTES = 64
        const val JPEG_MARK = 0xFF.toByte()
        const val JPEG_SOS = 0xDA.toByte()

        /** 다른 통합 문서 · 프로그램(DDE · OLE 연결)을 가리키는 부품의 형식 · 관계 이름(소문자) */
        const val LINK_TYPE = "externallink"

        /** 문서 안의 문서를 겹치는 깊이 */
        const val MAX_OBJECT_DEPTH = 3

        /** 화소 상한을 잡을 때 친 화소당 바이트 — 8비트 4채널 (§5-10) */
        const val BYTES_PER_PIXEL = 4

        /** 실행되는 내용의 형식 이름에 드는 말(소문자) — 매크로 · ActiveX */
        val ACTIVE_TYPES = listOf("vbaproject", "vbadata", "macroenabled", "activex")

        /** 실행되는 내용을 가리키는 관계 종류의 끝(소문자) */
        val ACTIVE_RELATIONS = listOf("/control", "/vbaproject", "/attachedtemplate")

        /** 열 때 바깥 자료에 연결하는 엑셀 부품 — 외부 데이터 연결 · 쿼리 표 (보안 스캔, 2026-12-11) */
        val EXTERNAL_DATA_TYPES = listOf("connections+xml", "querytable+xml")
        val EXTERNAL_DATA_RELATIONS = listOf("/connections", "/querytable")

        /** 워드의 altChunk 로 품는 다른 형식 — RTF · HTML · 메일. 위 검사(매크로 · 내장 개체 · DDE)를 거치지 않는다 (보안 스캔, 2026-12-11) */
        val FOREIGN_TYPES = listOf("application/rtf", "text/rtf", "text/html", "application/xhtml+xml", "message/rfc822", "multipart/related")
        const val MAX_XML_BYTES = 2L * 1024 * 1024
        const val RATIO_FLOOR_BYTES = 1024L * 1024
        val ZIP_LIKE = setOf("application/zip", "application/x-tika-ooxml")
        const val OOXML = "application/vnd.openxmlformats-officedocument"
        val OFFICE =
            mapOf(
                "xlsx" to OfficeType("$OOXML.spreadsheetml.sheet", "$OOXML.spreadsheetml.sheet.main+xml", "/xl/workbook.xml"),
                "docx" to OfficeType("$OOXML.wordprocessingml.document", "$OOXML.wordprocessingml.document.main+xml", "/word/document.xml", fields = true),
                "pptx" to OfficeType("$OOXML.presentationml.presentation", "$OOXML.presentationml.presentation.main+xml", "/ppt/presentation.xml"),
            )
    }
}
