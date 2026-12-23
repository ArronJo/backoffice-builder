package backoffice.server.attachment

import backoffice.server.web.ApiException
import org.apache.tika.Tika
import org.springframework.stereotype.Component
import org.w3c.dom.Document
import org.xml.sax.InputSource
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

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
        if ((type.group == UploadType.Group.OFFICE || type.group == UploadType.Group.TEXT) && SealedDocument.isDrm(raw)) return Checked(raw, type.mime)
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

    /** 글자 파일 — 판별 결과가 text/ 이고 0 바이트가 없다(엑셀 · 메모장이 저장하는 UTF-16 은 글자로 풀어서 본다). 내려받기만 한다 (§4-8) */
    private fun text(
        raw: ByteArray,
        detected: String,
        type: UploadType,
    ): Checked {
        val utf16 = raw.size >= 2 && ((raw[0] == UTF16_FE && raw[1] == UTF16_FF) || (raw[0] == UTF16_FF && raw[1] == UTF16_FE))
        val plain =
            if (utf16) {
                runCatching { Charsets.UTF_16.newDecoder().decode(ByteBuffer.wrap(raw)) }.getOrNull()?.none { it == '\u0000' } == true
            } else {
                raw.none { it == ZERO }
            }
        if (!detected.startsWith("text/") || !plain) throw ApiException.invalid("글자 파일이 아닙니다.")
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
        // 암호가 걸린 문서는 다시 저장할 수 없어 원본을 둔다. 여는 순간 메모리를 쓰는 개체 표를 막는 바이트 검사는 반드시 여는 것보다 먼저다 (§4-2-4)
        val marked = indexOf(raw, ENCRYPT) >= 0
        PdfScan.check(raw, marked)
        SlotDeadline.queue(pdfSlot)
        try {
            if (marked && PdfStructure.checkLocked(raw)) return Checked(raw, PDF)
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
            scanOffice(SealedDocument.withoutMark(raw), OFFICE.getValue(ext))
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
    ) {
        val entries = ZipLayout.entries(raw, AttachmentLimits.MAX_OFFICE_ENTRIES) ?: throw tooComplex()
        var mainFound = false
        var total = 0L
        val buffer = ByteArray(BUFFER_BYTES)
        for (entry in entries) {
            val path = entry.name.lowercase()
            if (path.endsWith("vbaproject.bin")) throw macro()
            val keep = path == CONTENT_TYPES
            val xml = ByteArrayOutputStream()
            var size = 0L
            ZipLayout.read(raw, entry, buffer) { n ->
                size += n
                total += n
                if (total > AttachmentLimits.MAX_OFFICE_BYTES) throw tooComplex()
                if (keep) {
                    if (size > MAX_XML_BYTES) throw tooComplex()
                    xml.write(buffer, 0, n)
                }
            }
            if (size > RATIO_FLOOR_BYTES && entry.compressedSize > 0 && size / entry.compressedSize > AttachmentLimits.MAX_OFFICE_RATIO) throw tooComplex()
            if (keep) mainFound = hasMainType(parse(xml.toByteArray()), mainType)
        }
        if (!mainFound) throw mismatch()
    }

    /**
     * `[Content_Types].xml` — 부품의 역할은 파일 이름이 아니라 여기의 형식이 정한다(이름은 마음대로 지을 수 있다).
     * ① 매크로 형식이 하나도 없다 ② 본문 형식(`…main+xml`)은 확장자의 형식 하나뿐이고, 본문 자리의 부품에 붙어 있다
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
                if (MACRO_TYPES.any { it in type }) throw macro()
                if (!type.endsWith("main+xml")) continue
                val part = attrs.getNamedItem("PartName")?.nodeValue?.trim()
                if (tag != "Override" || type != main.main.lowercase() || !part.equals(main.part, ignoreCase = true)) throw mismatch()
                found = true
            }
        }
        return found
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

    private fun macro() = ApiException.invalid("매크로가 있는 문서는 올릴 수 없습니다.")

    private fun tooComplex() = ApiException.invalid("문서의 압축을 풀면 너무 커서 올릴 수 없습니다.")

    private data class OfficeType(
        val mime: String,
        val main: String,
        /** 본문 부품의 자리 */
        val part: String,
    )

    private companion object {
        /** XML 요소를 겹치는 깊이의 상한 — 해석기가 깊이마다 메모리를 잡는다. JDK 기본값에 기대지 않는다 (보안 점검 F8, 2026-12-22) */
        const val MAX_DEPTH_KEY = "jdk.xml.maxElementDepth"
        const val MAX_DEPTH = "1000"
        const val JPEG = "image/jpeg"
        const val PNG = "image/png"
        const val PDF = "application/pdf"
        const val ZERO: Byte = 0
        const val UTF16_FE = 0xFE.toByte()
        const val UTF16_FF = 0xFF.toByte()
        val ENCRYPT = "/Encrypt".toByteArray(Charsets.US_ASCII)
        const val HWPX_MIME = "application/hwp+zip"
        val HWP_SIGNATURE = "HWP Document File".toByteArray(Charsets.US_ASCII)
        const val CONTENT_TYPES = "[content_types].xml"
        const val JPEG_QUALITY = 0.92f
        const val BUFFER_BYTES = 8192
        const val BITS_PER_BYTE = 8
        const val BYTE = 0xFF
        const val JPEG_MARK = 0xFF.toByte()
        const val JPEG_SOS = 0xDA.toByte()

        /** 화소 상한을 잡을 때 친 화소당 바이트 — 8비트 4채널 (§5-10) */
        const val BYTES_PER_PIXEL = 4

        /** 매크로를 담는 형식 이름에 드는 말(소문자) */
        val MACRO_TYPES = listOf("vbaproject", "vbadata", "macroenabled")
        const val MAX_XML_BYTES = 2L * 1024 * 1024
        const val RATIO_FLOOR_BYTES = 1024L * 1024
        val ZIP_LIKE = setOf("application/zip", "application/x-tika-ooxml")
        const val OOXML = "application/vnd.openxmlformats-officedocument"
        val OFFICE =
            mapOf(
                "xlsx" to OfficeType("$OOXML.spreadsheetml.sheet", "$OOXML.spreadsheetml.sheet.main+xml", "/xl/workbook.xml"),
                "docx" to OfficeType("$OOXML.wordprocessingml.document", "$OOXML.wordprocessingml.document.main+xml", "/word/document.xml"),
                "pptx" to OfficeType("$OOXML.presentationml.presentation", "$OOXML.presentationml.presentation.main+xml", "/ppt/presentation.xml"),
            )
    }
}
