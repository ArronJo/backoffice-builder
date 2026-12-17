package backoffice.server.attachment

/**
 * 첨부로 받을 수 있는 형식 — 시스템이 내용으로 판별할 수 있는 형식만 둔다 (docs/21. 파일 저장.md §4-8).
 * primary-owner 가 시스템 설정에서 형식마다 켜고 끈다([UploadTypeSettings]). 실행 파일 · 스크립트는 이 목록에 없어 켤 수 없다.
 * [detected] 는 Apache Tika 가 내용으로 판별한 형식(매개변수를 뗀 것) — 확장자와 맞지 않으면 거절한다 (§4-5).
 * [mime] 은 저장 · 내려줄 때 쓰는 형식 값이다. 판별 결과를 그대로 쓰지 않는다.
 */
enum class UploadType(
    val exts: List<String>,
    val group: Group,
    val label: String,
    val check: Check,
    val mime: String,
    val detected: Set<String>,
    val defaultOn: Boolean = true,
) {
    JPEG(listOf("jpg", "jpeg"), Group.IMAGE, "JPEG 그림", Check.CONTENT, "image/jpeg", setOf("image/jpeg")),
    PNG(listOf("png"), Group.IMAGE, "PNG 그림", Check.CONTENT, "image/png", setOf("image/png")),
    GIF(listOf("gif"), Group.IMAGE, "GIF 그림", Check.PICTURE, "image/gif", setOf("image/gif")),
    BMP(listOf("bmp"), Group.IMAGE, "BMP 그림", Check.PICTURE, "image/bmp", setOf("image/bmp", "image/x-ms-bmp")),
    PDF(listOf("pdf"), Group.OFFICE, "PDF 문서", Check.CONTENT, "application/pdf", setOf("application/pdf")),
    XLSX(listOf("xlsx"), Group.OFFICE, "엑셀 문서", Check.CONTENT, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", emptySet()),
    DOCX(listOf("docx"), Group.OFFICE, "워드 문서", Check.CONTENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", emptySet()),
    PPTX(listOf("pptx"), Group.OFFICE, "파워포인트 문서", Check.CONTENT, "application/vnd.openxmlformats-officedocument.presentationml.presentation", emptySet()),
    HWP(listOf("hwp"), Group.OFFICE, "한글 문서", Check.TYPE, "application/x-hwp", setOf("application/x-tika-msoffice")),
    HWPX(listOf("hwpx"), Group.OFFICE, "한글 문서 (HWPX)", Check.TYPE, "application/hwp+zip", setOf("application/zip")),
    TXT(listOf("txt"), Group.TEXT, "텍스트", Check.TEXT, "text/plain", emptySet()),
    LOG(listOf("log"), Group.TEXT, "로그", Check.TEXT, "text/plain", emptySet()),
    SQL(listOf("sql"), Group.TEXT, "SQL", Check.TEXT, "text/plain", emptySet()),
    MD(listOf("md"), Group.TEXT, "마크다운", Check.TEXT, "text/plain", emptySet()),
    CSV(listOf("csv"), Group.TEXT, "CSV", Check.TEXT, "text/csv", emptySet()),
    AI(listOf("ai"), Group.ILLUSTRATION, "일러스트레이터", Check.TYPE, "application/postscript", setOf("application/pdf", "application/postscript", "application/illustrator")),
    EML(listOf("eml"), Group.MAIL, "메일", Check.TYPE, "message/rfc822", setOf("message/rfc822")),
    ZIP(listOf("zip"), Group.ARCHIVE, "ZIP 압축", Check.LIST, "application/zip", setOf("application/zip", "application/x-tika-ooxml")),
    TAR(listOf("tar"), Group.ARCHIVE, "TAR 묶음", Check.LIST, "application/x-tar", setOf("application/x-tar")),
    SEVEN_Z(listOf("7z"), Group.ARCHIVE, "7z 압축", Check.LIST, "application/x-7z-compressed", setOf("application/x-7z-compressed")),
    RAR(listOf("rar"), Group.ARCHIVE, "RAR 압축", Check.TYPE, "application/vnd.rar", setOf("application/x-rar-compressed")),
    OGG(listOf("ogg"), Group.AUDIO, "OGG 소리", Check.TYPE, "audio/ogg", setOf("application/ogg", "audio/ogg", "audio/vorbis", "audio/opus", "video/ogg")),
    ;

    /** 시스템 설정의 열쇠 — 첫 확장자 */
    val key: String get() = exts.first()

    enum class Group(
        val label: String,
    ) {
        OFFICE("문서"),
        TEXT("텍스트"),
        IMAGE("이미지"),
        ILLUSTRATION("일러스트"),
        MAIL("메일"),
        ARCHIVE("압축"),
        AUDIO("소리"),
    }

    /** 검사 수준 — 화면에 그대로 보인다 (docs/21. 파일 저장.md §4-8) */
    enum class Check(
        val label: String,
    ) {
        /** 내용을 열어 능동 내용을 막거나 다시 만든다 (§4-1 ~ §4-6) */
        CONTENT("내용 검사"),

        /** 그림으로 열리는지 확인 — 원본을 그대로 둔다 */
        PICTURE("그림으로 열리는지 확인"),

        /** 글자 파일인지 확인 — 0 바이트가 없다 */
        TEXT("글자 파일인지 확인"),

        /** 압축 안의 이름 목록 검사 — 실행 파일 · 다른 압축 · 암호 (§4-9) */
        LIST("안의 목록 검사"),

        /** 형식만 확인 — 안의 악성 내용은 보지 못한다 */
        TYPE("형식만 확인"),
    }

    companion object {
        fun ofExt(ext: String): UploadType? = entries.firstOrNull { ext in it.exts }

        fun ofKey(key: String): UploadType? = entries.firstOrNull { it.key == key }
    }
}
