package backoffice.server.attachment

import backoffice.server.web.ApiException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * PDF 의 능동 내용 검사 — 스크립트 · 프로그램 실행 · 내장 파일 · 양식 전송이 든 문서와 암호가 걸린 문서를 거절한다 (docs/21. 파일 저장.md §4-2-1).
 *
 * 이 단계는 PDF 해석기를 쓰지 않는다 — 해석기 검사는 [PdfStructure] 가 따로 하고, 둘 다 통과해야 받는다 (사용자 결정 2026-12-15). 동작의 종류는 이름(`/JavaScript` · `/Launch` …)으로 적히고 이름은 압축되지 않은 자리나 개체 묶음(`ObjStm`)에만 있으므로,
 * ① 파일 전체에서 이름을 읽고(`#41` 같은 16진 표기는 풀어서) ② `stream` 뒤의 자료가 deflate 로 풀리면 푼 내용에서도 이름을 읽는다.
 * 개체는 xref 가 가리키는 어느 자리에나 있을 수 있어 "스트림 안" 을 건너뛰지 않는다 — 파일의 모든 바이트를 본다.
 * ③ 개체 묶음이 zlib 하나가 아닌 방식으로 눌려 있으면 ② 로 안을 볼 수 없으므로, `obj` 낱말 뒤의 사전을 문법대로 읽어([Dict]) 그런 묶음을 거절한다.
 * 개체 표(xref) 스트림도 같다 — 해석기가 여는 순간 통째로 풀어 메모리에 올리므로, zlib 하나로만 눌려 있고 항목 수가 상한 안이어야 한다.
 * 짧은 이름(`/JS` · `/AA`)은 찾지 않는다. 그림 자료의 바이트와 우연히 겹치고, 동작이 되려면 어차피 긴 이름(`/S /JavaScript`)이 함께 있어야 한다.
 * ④ 그림 스트림(`/Subtype /Image` 사전 바로 뒤의 `stream`)은 풀지 않는다 — 그림 자료에는 동작이 들 자리가 없고, 풀면 스캔 문서가 상한에 걸리고
 *    그림 바이트가 이름과 우연히 겹쳐 정상 문서를 거절한다. 개체 묶음 표시(③ 의 판정)가 함께 있으면 그림으로 보지 않는다 (모의해킹 6차 판단, 사용자 결정 2026-12-10).
 * 암호가 걸린 문서도 이 검사를 먼저 거친다. 암호 표시를 다른 표기로 숨긴 문서는 거절한다. 평문은 메모리에서만 다룬다 (§3-4)
 */
internal object PdfScan {
    /** [locked] 면 암호 표시를 거절하지 않는다 — 암호화하지 않는 자리(이름 · 개체 표)는 암호가 걸린 문서에서도 똑같이 본다 (§4-2-4) */
    fun check(
        raw: ByteArray,
        locked: Boolean = false,
    ) {
        val names = Names(locked)
        for (b in raw) names.feed(b)
        names.end()
        val images = checkObjectStreams(raw)
        val work = Work(raw, AttachmentLimits.MAX_OFFICE_BYTES, raw.size.toLong() * INPUT_TIMES + BUDGET_BASE, locked)
        try {
            var at = indexOf(raw, STREAM, 0)
            while (at >= 0) {
                if (at !in images) for (start in dataStarts(raw, at + STREAM.size)) work.tryAt(start)
                at = indexOf(raw, STREAM, at + 1)
            }
        } finally {
            work.end()
        }
    }

    /**
     * 자료가 시작할 수 있는 자리들 — 규격은 `stream` 뒤에 CRLF 나 LF 하나지만, 관대한 해석기는 빈칸 · 탭 · 주석을 더 건너뛴다.
     * 어느 해석기가 읽는 자리든 풀어 보도록 후보를 모두 낸다 (모의해킹 6차, 2026-12-09)
     */
    private fun dataStarts(
        raw: ByteArray,
        after: Int,
    ): Set<Int> {
        val out = linkedSetOf(after)
        var spec = after
        if (spec < raw.size && raw[spec] == CR) spec++
        if (spec < raw.size && raw[spec] == LF) spec++
        out += spec
        // 빈칸 · 탭을 지나 줄 끝 하나까지
        var line = after
        while (line < raw.size && (raw[line].toInt() == ' '.code || raw[line].toInt() == '\t'.code)) line++
        // 주석은 정해진 폭까지만 건너뛴다 — 끝까지 읽으면 `stream%` 을 한 줄에 되풀이한 파일에서 stream 마다 줄 끝까지 다시 읽어 제곱 시간이 걸린다 (보안 스캔, 2026-12-11)
        if (line < raw.size && raw[line].toInt() == '%'.code) {
            val stop = minOf(raw.size, line + MAX_COMMENT_SKIP)
            while (line < stop && raw[line] != CR && raw[line] != LF) line++
        }
        if (line < raw.size && raw[line] == CR) line++
        if (line < raw.size && raw[line] == LF) line++
        out += line
        // 공백 전부
        var all = after
        while (all < raw.size && raw[all].toInt() and BYTE in BLANKS) all++
        out += all
        return out
    }

    /**
     * 풀기 — 내놓은 양과 읽은 양에 모두 상한을 둔다. 읽은 양을 세지 않으면 내놓는 것 없이 끝까지 읽히는 자료를 `stream` 마다 되풀이해 요청을 붙잡는다.
     * 몇 바이트 만에 깨지는 자료를 `stream` 마다 놓으면 읽은 양은 거의 늘지 않고 시도 횟수만 늘어난다 — 깨진 시도마다 JDK 가 예외를 만들며 호출 스택 전체를 적어 시도 하나가 수 µs 다.
     * 그래서 시도 하나를 적어도 [ATTEMPT_COST] 를 읽은 것으로 세고, 시도 수를 [MAX_ATTEMPTS] 로 묶는다 (보안 점검 F10, 2026-12-22).
     * 풀개는 시도마다 만들지 않고 [Inflater.reset] 으로 다시 쓴다
     */
    private class Work(
        private val raw: ByteArray,
        private var outputLeft: Long,
        private var inputLeft: Long,
        private val locked: Boolean,
    ) {
        private val buffer = ByteArray(BUFFER_BYTES)
        private val zlib = Inflater(false)
        private val headerless = Inflater(true)
        private var attempts = 0

        fun end() {
            zlib.end()
            headerless.end()
        }

        fun tryAt(start: Int) {
            if (start + 2 > raw.size) return
            val first = raw[start].toInt() and BYTE
            val zlibShaped = first and ZLIB_METHOD_MASK == ZLIB_DEFLATE
            // zlib(RFC 1950)로 끝까지 풀리지 않으면 머리글 없는 deflate(RFC 1951)로도 풀어 본다 — 관대한 해석기는 그것도 FlateDecode 로 읽는다
            if (zlibShaped && ((first shl BITS) or (raw[start + 1].toInt() and BYTE)) % ZLIB_CHECK == 0 && inflate(start, false)) return
            inflate(start, true)
            // 머리글의 창 크기 칸 등이 틀려 zlib 로는 안 풀려도, 머리글 두 바이트를 떼면 풀리는 자료
            if (zlibShaped) inflate(start + 2, true)
        }

        /** 푼 내용에서 이름을 읽는다. [bare] 면 머리글 없는 deflate 로 푼다. @return 끝까지 풀렸는가 */
        private fun inflate(
            start: Int,
            bare: Boolean,
        ): Boolean {
            if (start >= raw.size) return false
            if (++attempts > MAX_ATTEMPTS) throw ApiException.invalid("문서를 읽을 수 없습니다.")
            val inflater = if (bare) headerless else zlib
            inflater.reset()
            var finished = false
            var counted = 0L
            val names = Names(locked)
            try {
                inflater.setInput(raw, start, raw.size - start)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    // 더 나올 것이 없으면 멈춘다 — 입력이 모자라거나 사전을 바라는 자료에서 돌지 않게
                    if (n == 0 && !inflater.finished()) break
                    outputLeft -= n
                    counted += n
                    if (outputLeft < 0) throw ApiException.invalid("문서의 압축을 풀면 너무 커서 올릴 수 없습니다.")
                    if (inflater.bytesRead > inputLeft) throw ApiException.invalid("문서를 읽을 수 없습니다.")
                    for (i in 0 until n) names.feed(buffer[i])
                }
                finished = inflater.finished()
            } catch (_: DataFormatException) {
                // deflate 자료가 아니거나 깨졌다 — 풀린 데까지만 본다
            } finally {
                inputLeft -= maxOf(inflater.bytesRead, ATTEMPT_COST)
                // 깨지면서 예외로 끝난 풀기도 그때까지 푼 양을 센다 — 세지 않으면 64KB 씩 풀고 깨지는 자료를 되풀이한다
                outputLeft -= inflater.bytesWritten - counted
            }
            if (outputLeft < 0) throw ApiException.invalid("문서의 압축을 풀면 너무 커서 올릴 수 없습니다.")
            if (inputLeft < 0) throw ApiException.invalid("문서를 읽을 수 없습니다.")
            names.end()
            return finished
        }
    }

    /**
     * 개체 묶음은 zlib 하나로만 눌려 있어야 한다 — 다른 필터 · 겹친 필터 · 예측기를 쓰면 위의 풀기로 안을 볼 수 없다.
     * 해석기가 개체를 읽기 시작하는 자리(`obj` 낱말)마다 뒤따르는 사전을 문법대로 읽는다 — 글자 찾기로 자르면
     * 16진 이름(`/F#69lter`) · 문자열 안의 낱말(`(stream)`) · 주석 · 긴 채움으로 판정을 비켜 간다 (모의해킹 5차, 2026-12-09).
     * 읽는 양에 상한을 둔다 — 겹겹이 쌓은 `obj <<` 로 같은 자리를 되풀이해 읽히지 못하게
     */
    private fun checkObjectStreams(raw: ByteArray): Set<Int> {
        val images = HashSet<Int>()
        var budget = raw.size.toLong() * BUDGET_TIMES + BUDGET_BASE
        var entriesLeft = MAX_XREF_ENTRIES
        var i = indexOf(raw, OBJ, 0)
        while (i >= 0) {
            val after = i + OBJ.size
            // 앞은 공백 · 구분자 · 숫자(`1 0obj` 로 붙여 써도 읽는 해석기가 있다), 뒤는 공백 · 구분자 — `endobj` 는 아니다
            val before = if (i == 0) ' '.code else raw[i - 1].toInt() and BYTE
            val bounded = (before in DELIMITERS || before in '0'.code..'9'.code) && (after >= raw.size || raw[after].toInt() and BYTE in DELIMITERS)
            if (bounded) {
                val dict = Dict(raw, after)
                dict.read()
                budget -= dict.used
                entriesLeft -= dict.xrefEntries()
                if (budget < 0 || entriesLeft < 0 || dict.hidden()) throw ApiException.invalid("문서를 읽을 수 없습니다.")
                dict.imageStream()?.let(images::add)
            }
            i = indexOf(raw, OBJ, i + 1)
        }
        return images
    }

    /** `obj` 뒤의 사전 `<< … >>` 하나를 읽어 그 안의 이름을 모은다. 사전이 아니거나 닫히지 않으면 모은 것으로만 판정한다 */
    private class Dict(
        private val raw: ByteArray,
        private val start: Int,
    ) {
        private var at = start
        private val names = HashSet<String>()

        /** `/Filter` 이름이 끝난 자리들 — 그 뒤의 값을 본다 */
        private val filters = ArrayList<Int>()

        /** 맨 바깥 사전의 `/Index` · `/Size` 이름이 끝난 자리들 */
        private val indexes = ArrayList<Int>()
        private val sizes = ArrayList<Int>()
        val used: Int get() = at - start

        /** 사전을 끝까지(`>>`) 읽었는가 */
        var closed = false
            private set

        fun read() {
            skipBlank()
            if (!open()) return
            var depth = 1
            while (depth > 0 && at < raw.size) {
                when (raw[at].toInt() and BYTE) {
                    '%'.code -> {
                        skipComment()
                    }

                    '('.code -> {
                        skipString()
                    }

                    '/'.code -> {
                        when (name()) {
                            "Filter" -> filters += at
                            "Index" -> if (depth == 1) indexes += at
                            "Size" -> if (depth == 1) sizes += at
                        }
                    }

                    '<'.code -> {
                        if (open()) depth++ else skipHex()
                    }

                    '>'.code -> {
                        if (peek(1) == '>'.code) {
                            depth--
                            at += 2
                        } else {
                            at++
                        }
                    }

                    else -> {
                        at++
                    }
                }
            }
            closed = depth == 0
            end = at
        }

        /** 사전이 닫힌 바로 뒤 자리 */
        private var end = start

        /**
         * 개체 묶음인데 zlib 하나로 풀 수 없게 적혀 있는가.
         * 묶음인지는 `/Type /ObjStm` 만으로 보지 않는다 — 해석기는 xref 가 가리키면 묶음으로 읽고, 종류 이름은 빼거나 간접 참조로 숨길 수 있다.
         * 묶음에 꼭 있어야 하는 `/N` 과 `/First` 가 함께 있거나 `/Extends` 가 있으면 묶음이다
         */
        fun hidden(): Boolean {
            if (xref() && (names.any { it in OTHER_CODING - PARAMETERS } || filters.any { !onlyFlate(it, end) })) return true
            if (!bundle()) return false
            return names.any { it in OTHER_CODING } || filters.any { !onlyFlate(it, end) }
        }

        /** 개체 표(xref) 스트림인가 — 해석기는 종류 이름이 없어도 자리만 맞으면 표로 읽는다. 글꼴 사전도 `/W` 를 쓰지만 아래 이름은 없다 */
        private fun xref() = "XRef" in names || ("W" in names && (filters.isNotEmpty() || indexes.isNotEmpty() || sizes.isNotEmpty()))

        /**
         * 개체 표 스트림이 펼칠 항목 수 — 해석기는 이 수만큼 메모리에 항목을 만든다. 눌러 두면 작은 파일로 수억 개를 적을 수 있다 (보안 점검 F5, 2026-12-22).
         * 숫자로 바로 적지 않았으면 셀 수 없으므로 상한을 넘긴 것으로 본다
         */
        fun xrefEntries(): Long {
            if (!xref()) return 0
            return if (indexes.isNotEmpty()) {
                indexes.sumOf(::indexCount)
            } else {
                sizes.sumOf {
                    at = it
                    number()
                }
            }
        }

        /** `[처음 개수 처음 개수 …]` 의 개수 합 */
        private fun indexCount(from: Int): Long {
            at = from
            skipBlank()
            if (peek(0) != '['.code) return TOO_MANY
            at++
            var sum = 0L
            var first = true
            while (true) {
                skipBlank()
                if (peek(0) == ']'.code) return sum
                val n = number()
                if (n == TOO_MANY) return TOO_MANY
                if (!first) sum += n
                first = !first
            }
        }

        private fun number(): Long {
            skipBlank()
            var n = 0L
            val from = at
            while (peek(0) in '0'.code..'9'.code) {
                n = minOf(n * DECIMAL + (peek(0) - '0'.code), TOO_MANY)
                at++
            }
            return if (at == from || (at < raw.size && peek(0) !in DELIMITERS)) TOO_MANY else n
        }

        /**
         * 그림 스트림이면 그 `stream` 낱말의 자리 — 사전이 닫힌 바로 뒤(공백만 사이)에 `stream` 이 있고, 사전에 `/Subtype` 과 `/Image` 가 있으며
         * 개체 묶음 표시가 없을 때만. [read] 뒤에 부른다
         */
        fun imageStream(): Int? {
            if (!closed || "Subtype" !in names || "Image" !in names || bundle()) return null
            var p = end
            // 빈칸을 길게 두고 사전만 되풀이하면 같은 빈칸을 거듭 읽는다 — 길면 그림으로 보지 않는다(그림이 아니면 더 엄하게 검사한다)
            while (p < raw.size && p - end < MAX_GAP && raw[p].toInt() and BYTE in BLANKS) p++
            for (k in STREAM.indices) if (p + k >= raw.size || raw[p + k] != STREAM[k]) return null
            return p
        }

        private fun bundle() = OBJECT_STREAM in names || ("N" in names && "First" in names) || "Extends" in names

        /** `/Filter` 의 값이 `/FlateDecode` 하나(이름 그대로이거나 배열에 그것만)인가 — 간접 참조 · 여러 필터는 아니다 */
        private fun onlyFlate(
            from: Int,
            end: Int,
        ): Boolean {
            at = from
            skipBlank()
            val array = peek(0) == '['.code
            if (array) {
                at++
                skipBlank()
            }
            if (peek(0) != '/'.code || name() != "FlateDecode") return false
            if (!array) return at <= end
            skipBlank()
            return peek(0) == ']'.code
        }

        private fun peek(ahead: Int) = if (at + ahead < raw.size) raw[at + ahead].toInt() and BYTE else -1

        private fun open(): Boolean {
            if (peek(0) != '<'.code || peek(1) != '<'.code) return false
            at += 2
            return true
        }

        private fun skipBlank() {
            while (at < raw.size) {
                val c = raw[at].toInt() and BYTE
                if (c == '%'.code) {
                    skipComment()
                } else if (c in BLANKS) {
                    at++
                } else {
                    return
                }
            }
        }

        private fun skipComment() {
            while (at < raw.size && raw[at] != CR && raw[at] != LF) at++
        }

        /** 문자열 `( … )` — 괄호가 겹칠 수 있고 `\` 뒤의 글자는 그대로 넘긴다 */
        private fun skipString() {
            var depth = 0
            while (at < raw.size) {
                when (raw[at].toInt() and BYTE) {
                    '\\'.code -> at++
                    '('.code -> depth++
                    ')'.code -> depth--
                }
                at++
                if (depth == 0) return
            }
        }

        private fun skipHex() {
            while (at < raw.size && raw[at].toInt() and BYTE != '>'.code) at++
            at++
        }

        private fun name(): String {
            at++
            val text = StringBuilder()
            while (at < raw.size) {
                var c = raw[at].toInt() and BYTE
                if (c in DELIMITERS) break
                if (c == '#'.code && Character.digit(peek(1), HEX) >= 0 && Character.digit(peek(2), HEX) >= 0) {
                    c = Character.digit(peek(1), HEX) * HEX + Character.digit(peek(2), HEX)
                    at += 2
                }
                if (text.length < MAX_NAME) text.append(c.toChar())
                at++
            }
            return text.toString().also { names += it }
        }
    }

    private fun indexOf(
        raw: ByteArray,
        word: ByteArray,
        from: Int,
    ): Int {
        var i = from
        val last = raw.size - word.size
        while (i <= last) {
            var k = 0
            while (k < word.size && raw[i + k] == word[k]) k++
            if (k == word.size) return i
            i++
        }
        return -1
    }

    /**
     * 바이트를 받아 이름(`/…`)을 읽는다 — `#hh` 는 풀어서. 거절할 이름이면 던진다.
     * 문자열 `( … )` 안의 글자는 이름이 아니다 — 본문의 `//Encrypt` · `/JavaScript` 같은 글자로 정상 문서를 거절하지 않게 건너뛴다.
     * 단 [MAX_STRING] 안에서 닫히는 문자열만 건너뛴다. 닫히지 않거나 길면 모은 바이트를 다시 이름 검사에 넣는다 — 괄호 하나로 뒤를 숨기지 못하게.
     * 다시 넣는 바이트 안의 `(` 는 문자열 시작으로 보지 않는다 — 바이트마다 많아야 두 번 읽어 `((((…` 로 검사 시간을 늘리지 못한다.
     * 문자열에 숨긴 동작은 해석기 검사([PdfStructure])가 본다 (사용자 결정, 2026-12-15)
     */
    private class Names(
        private val locked: Boolean,
    ) {
        private val name = StringBuilder()
        private var inName = false
        private var hex = -1
        private var hexLeft = 0

        /** 문자열 후보 — `(` 뒤의 바이트를 닫힐 때까지 모은다 */
        private var inString = false
        private var depth = 0
        private var escaped = false

        // 문자열을 만났을 때만 잡는다 — 풀기 시도마다 새 Names 를 만들므로 곧 깨지는 시도가 4KB 씩 잡지 않게
        private val held by lazy(LazyThreadSafetyMode.NONE) { ByteArray(MAX_STRING) }
        private var size = 0

        fun feed(b: Byte) {
            if (inString) hold(b) else token(b, replay = false)
        }

        /** 끝 — 닫히지 않은 문자열은 이름 검사에 다시 넣는다 */
        fun end() {
            if (inString) release()
            endName()
        }

        private fun hold(b: Byte) {
            if (size == held.size) {
                release()
                token(b, replay = false)
                return
            }
            held[size++] = b
            val c = b.toInt() and BYTE
            when {
                escaped -> {
                    escaped = false
                }

                c == '\\'.code -> {
                    escaped = true
                }

                c == '('.code -> {
                    depth++
                }

                c == ')'.code -> {
                    if (--depth == 0) {
                        inString = false
                        size = 0
                    }
                }
            }
        }

        /** 문자열로 보지 않기로 한 바이트를 이름 검사에 다시 넣는다 */
        private fun release() {
            inString = false
            val n = size
            size = 0
            for (i in 0 until n) token(held[i], replay = true)
        }

        private fun token(
            b: Byte,
            replay: Boolean,
        ) {
            val c = b.toInt() and BYTE
            if (c == '('.code && !replay) {
                endName()
                inString = true
                depth = 1
                escaped = false
                return
            }
            if (!inName) {
                if (c == '/'.code) start()
                return
            }
            if (hexLeft > 0) {
                val d = Character.digit(c, HEX)
                if (d >= 0) {
                    hex = hex * HEX + d
                    if (--hexLeft == 0) add(hex)
                    return
                }
                hexLeft = 0
            }
            when {
                c == '#'.code -> {
                    hex = 0
                    hexLeft = 2
                }

                c in DELIMITERS -> {
                    endName()
                    if (c == '/'.code) start()
                }

                else -> {
                    add(c)
                }
            }
        }

        private fun endName() {
            if (!inName) return
            inName = false
            val text = name.toString()
            if (text == "Encrypt" && !locked) throw ApiException.invalid("암호가 걸린 PDF 를 읽을 수 없습니다.")
            if (text in ACTIVE) throw ApiException.invalid("스크립트 · 프로그램 실행 · 내장 파일이 든 PDF 는 올릴 수 없습니다.")
        }

        private fun start() {
            inName = true
            name.setLength(0)
        }

        private fun add(c: Int) {
            if (name.length < MAX_NAME) name.append(c.toChar())
        }
    }

    private const val OBJECT_STREAM = "ObjStm"

    /**
     * 능동 내용의 이름 — 스크립트 · 프로그램 실행 · 내장 파일 · 리치 미디어 · XFA 양식 · 양식 전송 · 자료 들여오기 · 내장 문서로 이동.
     * Rendition(/JS 를 실을 수 있다) · GoToR(다른 파일 열기) · Movie · Sound · 3D 주석의 스크립트(OnInstantiate · 3DD) 도 막는다 (보안 스캔, 2026-12-11)
     */
    internal val ACTIVE =
        setOf(
            "JavaScript",
            "Launch",
            "EmbeddedFile",
            "EmbeddedFiles",
            "RichMedia",
            "XFA",
            "SubmitForm",
            "ImportData",
            "GoToE",
            "Rendition",
            "GoToR",
            "Movie",
            "Sound",
            "OnInstantiate",
            "3DD",
        )

    /** 개체 묶음의 사전에 있으면 zlib 하나로 풀 수 없다는 이름 — 다른 필터(줄임 이름 포함) · 풀기 매개변수 · 바깥 파일 */
    private val OTHER_CODING =
        setOf(
            "ASCIIHexDecode",
            "ASCII85Decode",
            "LZWDecode",
            "RunLengthDecode",
            "CCITTFaxDecode",
            "JBIG2Decode",
            "DCTDecode",
            "JPXDecode",
            "Crypt",
            "AHx",
            "A85",
            "LZW",
            "RL",
            "CCF",
            "DCT",
            "Fl",
            "DecodeParms",
            "DP",
            "F",
            "FFilter",
            "FDecodeParms",
        )

    /** 개체 표 스트림은 예측기를 흔히 쓴다 */
    private val PARAMETERS = setOf("DecodeParms", "DP")

    /** 문서 하나의 개체 표 스트림이 적는 항목 수의 상한 — 30MB 문서의 개체 수를 넉넉히 넘는다 */
    private const val MAX_XREF_ENTRIES = 1_000_000L
    private const val TOO_MANY = 1_000_000_000_000L
    private const val DECIMAL = 10

    /** 공백 — NUL · 탭 · LF · FF · CR · 빈칸 */
    private val BLANKS = setOf(0, 9, 10, 12, 13, 32)

    /** 이름을 끝내는 글자 — 공백과 구분자 */
    private val DELIMITERS = BLANKS + "()<>[]{}/%".map { it.code }
    private val STREAM = "stream".toByteArray(Charsets.ISO_8859_1)
    private val OBJ = "obj".toByteArray(Charsets.ISO_8859_1)
    private const val CR: Byte = 13
    private const val LF: Byte = 10
    private const val BYTE = 0xFF
    private const val BITS = 8
    private const val HEX = 16
    private const val MAX_NAME = 32
    private const val MAX_COMMENT_SKIP = 256

    /** 건너뛸 문자열의 최대 길이 — 넘으면 문자열로 보지 않고 검사한다 */
    private const val MAX_STRING = 4096
    private const val BUFFER_BYTES = 65_536
    private const val BUDGET_TIMES = 2
    private const val BUDGET_BASE = 1_048_576L

    /** 풀며 읽는 입력의 상한 — 파일 크기의 몇 배까지. 정상 문서는 자료마다 한 번씩(후보 자리 몇 곳) 읽어 이 안에 든다 */
    private const val INPUT_TIMES = 8

    /**
     * 풀기 시도 한 번을 적어도 이만큼 읽은 것으로 센다 — 시도 수가 파일 1바이트당 INPUT_TIMES / ATTEMPT_COST(1/8) 를 넘지 못한다.
     * 스트림이 많은 정상 문서(PDFBox 로 만든 빈 내용 스트림 4개짜리 쪽)도 시도 하나에 상한 몫이 약 180바이트라 이 값으로 세도 상한의 40% 안에 든다
     */
    private const val ATTEMPT_COST = 64L

    /** 문서 하나의 풀기 시도 상한 — 넘으면 거절한다. 정상 문서는 스트림 하나에 시도 6번 안팎이라(2,000쪽 문서 약 2만 4천 번) 스트림 16만 개 남짓까지 받는다 */
    private const val MAX_ATTEMPTS = 1_000_000

    /** 그림 사전과 `stream` 낱말 사이에 받는 빈칸 수 */
    private const val MAX_GAP = 1024
    private const val ZLIB_METHOD_MASK = 0x0F
    private const val ZLIB_DEFLATE = 8
    private const val ZLIB_CHECK = 31
}
