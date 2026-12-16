package backoffice.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * 빌더 CLI (docs/14. 빌더 구조.md §5-3 · docs/15. 품질 검사.md §7). 업무 프로젝트에서는 Gradle 태스크로 부른다.
 *
 * | 명령 | 인자 | 하는 일 |
 * |---|---|---|
 * | generate | `<정의 폴더> <업무 저장소> <패키지>` | 정의대로 만든다 |
 * | check | 같음 | 다시 만들어 보고 생성 파일이 다르면 실패 (§3-4) |
 * | licenses | `[--report=<json>] BE=<bom.json> FE=<fe.cdx.json>` | GPL · AGPL 이 있으면 실패 (15 §4-1). `--report` 면 패키지마다 판정을 쓴다 (15 §4-8) |
 * | oss | `<출력 json> BE=<…> FE=<…>` | 오픈소스 고지 목록 (15 §4-5) |
 * | cbom | `<출력 json>` | CBOM (15 §4-2) |
 * | internal | `<bom.json> <그룹>` | 그 그룹의 라이선스 없는 구성요소에 사내 전용 표시 (15 §4-7) |
 * | svg | `<폴더>...` | 폴더 안의 SVG 를 허용 목록으로 검사한다. 어긋나면 실패 (15 §8) |
 *
 * 종료 코드 — 0 통과 · 1 검사 실패 · 2 사용법 오류.
 */
fun main(args: Array<String>) {
    exitProcess(run(args.toList()))
}

fun run(args: List<String>): Int {
    val cmd = args.firstOrNull() ?: return usage()
    val rest = args.drop(1)
    return try {
        when (cmd) {
            "generate", "check" -> generate(cmd, rest)
            "licenses" -> licenses(rest)
            "oss" -> oss(rest)
            "cbom" -> cbom(rest)
            "internal" -> internal(rest)
            "svg" -> svg(rest)
            else -> usage()
        }
    } catch (e: Definitions.InvalidException) {
        System.err.println("정의 파일 오류 — 만들지 않았다")
        e.problems.forEach { System.err.println("  $it") }
        1
    }
}

private fun generate(
    cmd: String,
    rest: List<String>,
): Int {
    if (rest.size != 3) return usage()
    val (defsDir, rootDir, pkg) = rest
    if (!Regex("^[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)+$").matches(pkg)) {
        System.err.println("패키지 이름이 올바르지 않다: $pkg")
        return 2
    }
    val root = Path.of(rootDir)
    val defs = Definitions.load(Path.of(defsDir), root)
    val g = Generator(defs, root, pkg)
    if (cmd == "check") {
        val diff = g.differences()
        if (diff.isNotEmpty()) {
            System.err.println("생성 파일이 정의와 다르다 — 정의를 고쳤으면 ./gradlew generate, 생성 파일을 손으로 고쳤으면 custom/ 으로 옮긴다")
            diff.forEach { System.err.println("  $it") }
            return 1
        }
        println("생성 파일 비교 통과 — 정의 ${defs.size}개")
        return 0
    }
    val n = g.write()
    println("정의 ${defs.size}개 — 파일 ${n}개를 썼다")
    return 0
}

private fun licenses(rest: List<String>): Int {
    val report = rest.firstOrNull { it.startsWith("--report=") }?.removePrefix("--report=")
    val boms = rest.filterNot { it.startsWith("--report=") }
    if (boms.isEmpty()) return usage()
    val all = Boms.read(boms)
    report?.let {
        Path
            .of(it)
            .toAbsolutePath()
            .parent
            ?.let(Files::createDirectories)
        Files.writeString(Path.of(it), Boms.verdictJson(all))
    }
    val packages = all.filterNot(Boms::internal)
    val bad = packages.filter(Boms::forbidden)
    packages.filter(Boms::unknown).forEach { println("라이선스 확인 필요 — ${it.group} ${it.name} ${it.version}") }
    if (bad.isNotEmpty()) {
        bad.forEach { System.err.println("GPL · AGPL — ${it.group} ${it.name} ${it.version} (${it.expression ?: it.licenses.joinToString { l -> l.label }})") }
        System.err.println("라이선스 검사 실패 — ${bad.size}개")
        return 1
    }
    println("라이선스 검사 통과 — 패키지 ${packages.size}개 (사내 전용 ${all.size - packages.size}개는 뺐다)")
    return 0
}

private fun oss(rest: List<String>): Int {
    if (rest.size < 2) return usage()
    val out = Path.of(rest[0])
    val all = Boms.read(rest.drop(1))
    val packages = all.filterNot(Boms::internal)
    out.toAbsolutePath().parent?.let(Files::createDirectories)
    Files.writeString(out, Boms.ossJson(packages))
    println("오픈소스 고지 목록을 썼다 — $out (패키지 ${packages.size}개, 사내 전용 ${all.size - packages.size}개는 뺐다)")
    return 0
}

private fun cbom(rest: List<String>): Int {
    if (rest.size != 1) return usage()
    val n = Boms.cbom(Path.of(rest[0]))
    println("CBOM 을 썼다 — ${rest[0]} (알고리즘 ${n}개, CycloneDX 1.6 스키마 검사 통과)")
    return 0
}

private fun internal(rest: List<String>): Int {
    if (rest.size != 2) return usage()
    val n = Boms.markInternal(Path.of(rest[0]), rest[1])
    println("사내 전용 표시를 붙였다 — ${rest[0]} (${rest[1]} 구성요소 ${n}개, CycloneDX 스키마 검사 통과)")
    return 0
}

private fun svg(rest: List<String>): Int = if (rest.isEmpty()) usage() else SvgCheck.run(rest)

private fun usage(): Int {
    System.err.println(
        """
        사용법:
          cli generate <정의 폴더> <업무 저장소> <패키지>
          cli check    <정의 폴더> <업무 저장소> <패키지>
          cli licenses [--report=<json>] BE=<bom.json> FE=<fe.cdx.json>
          cli oss      <출력 json> BE=<bom.json> FE=<fe.cdx.json>
          cli cbom     <출력 json>
          cli internal <bom.json> <그룹>
          cli svg      <폴더>...
        """.trimIndent(),
    )
    return 2
}
