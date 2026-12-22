package backoffice.server.attachment

import java.text.Normalizer

/**
 * tar 링크 판정 (docs/21. 파일 저장.md §4-9-6) — 풀었을 때 맨 위 폴더 밖으로 나가는 링크를 찾는다. 이름 문자열만 다루고 파일을 만들지 않는다.
 *
 * - 심볼릭 링크의 대상은 링크가 있는 폴더 기준, 하드 링크의 대상은 맨 위 기준으로 따라간다. 지나는 길의 다른 심볼릭 링크도 따라간다(순서와 무관하게 압축 안 전부).
 * - 심볼릭 링크 아래에 놓이거나 심볼릭 링크와 이름이 같은 항목은 그것만으로 밖으로 나간 것으로 본다 — 푸는 프로그램이 링크를 따라 쓴다.
 * - `\` 는 구분자로 읽는 프로그램과 글자로 읽는 프로그램이 있어 두 가지로 다 보고, 하나라도 나가면 나간 것이다.
 * - 파일 시스템이 같은 이름으로 보는 것은 같게 비교한다([fold]) — 대소문자, 한 글자를 나눠 적은 것(`é` 와 `e`+`´`), 끝의 점 · 빈칸 (보안 점검 F14, 2026-12-22).
 * - 따라가는 일은 [MAX_HOPS] · [MAX_WORK] 로 묶고, 넘으면 나간 것으로 본다.
 */
internal object TarLinks {
    /** 링크 하나를 풀 때 따라가는 다른 링크 수 상한 (Linux 의 40 과 같다) */
    const val MAX_HOPS = 40

    /** 압축 하나에서 따라가며 보는 글자 수 합계 상한 */
    const val MAX_WORK = 4_000_000

    /** [symlink] · [hardlink] 는 그 종류일 때만 대상 문자열 */
    class Item(
        val name: String,
        val symlink: String?,
        val hardlink: String?,
    )

    fun escapes(items: List<Item>): Boolean = escapes(items) { it.replace('\\', '/') } || escapes(items) { it }

    private fun escapes(
        items: List<Item>,
        read: (String) -> String,
    ): Boolean {
        val paths = items.map { segments(read(it.name)) }
        val links = HashMap<String, String>()
        for ((i, it) in items.withIndex()) {
            if (it.symlink != null && links.put(key(paths[i]), read(it.symlink)) != null) return true
        }
        val work = intArrayOf(0)
        return items.indices.any { escapes(items[it], paths[it], links, read, work) }
    }

    /** 항목 하나 — 맨 위 폴더 자신(`./`)은 링크일 때만 거절, 링크 아래에 놓인 항목 · 링크가 아닌데 링크와 이름이 같은 항목은 거절 */
    private fun escapes(
        item: Item,
        p: List<String>,
        links: Map<String, String>,
        read: (String) -> String,
        work: IntArray,
    ): Boolean {
        if (p.isEmpty()) return item.symlink != null || item.hardlink != null
        if (links.isNotEmpty()) {
            for (n in 1 until p.size) {
                val k = key(p.subList(0, n))
                work[0] += k.length
                if (work[0] > MAX_WORK || k in links) return true
            }
            if (item.symlink == null && key(p) in links) return true
        }
        return when {
            item.symlink != null -> resolve(p.dropLast(1), read(item.symlink), links, work)
            item.hardlink != null -> resolve(emptyList(), read(item.hardlink), links, work)
            else -> false
        }
    }

    /** [from] 폴더에서 [target] 을 따라간다. 밖으로 나가거나 상한을 넘으면 true */
    private fun resolve(
        from: List<String>,
        target: String,
        links: Map<String, String>,
        work: IntArray,
    ): Boolean {
        if (absolute(target)) return true
        val stack = ArrayList(from)
        val pending = ArrayDeque(target.split('/'))
        var hops = 0
        while (pending.isNotEmpty()) {
            val seg = pending.removeFirst()
            if (seg == "..") {
                if (stack.isEmpty()) return true
                stack.removeAt(stack.size - 1)
            } else if (seg.isNotEmpty() && seg != ".") {
                stack += seg
                val k = key(stack)
                work[0] += k.length
                if (work[0] > MAX_WORK) return true
                val next = links[k]
                if (next != null) {
                    if (++hops > MAX_HOPS || absolute(next)) return true
                    // 링크 자리를 대상으로 바꾼다 — 대상은 링크가 있는 폴더 기준
                    stack.removeAt(stack.size - 1)
                    next.split('/').asReversed().forEach(pending::addFirst)
                }
            }
        }
        return false
    }

    private fun absolute(t: String) = t.isBlank() || t.startsWith("/") || t.startsWith("\\") || DRIVE.containsMatchIn(t)

    private fun segments(name: String) = name.split('/').filter { it.isNotEmpty() && it != "." }

    private fun key(p: List<String>) = p.joinToString("/", transform = ::fold)

    /** 대문자까지 거치는 것은 소문자만으로 합쳐지지 않는 글자(`ſ`=`s` · `ς`=`σ`) 때문이다. 파일 시스템보다 넓게 합치는 쪽은 거절이 늘 뿐이다 */
    private fun fold(s: String): String {
        val plain = Normalizer.normalize(s, Normalizer.Form.NFD).replace(INVISIBLE, "").trimEnd('.', ' ')
        return Normalizer.normalize(plain.lowercase().uppercase(), Normalizer.Form.NFD)
    }

    private val INVISIBLE = Regex("\\p{Cf}")

    private val DRIVE = Regex("^[A-Za-z]:")
}
