package backoffice.cli;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * 저장소의 SVG 검사 (docs/15. 품질 검사.md §8). 빌드 · 기동 전에 돌고, 하나라도 어긋나면 멈춘다.
 * SVG 는 그림이지만 스크립트를 담을 수 있다. 고치지 않고 허용 목록 밖이면 거절한다 — 정화기가 아니다.
 * XML 해석은 JDK StAX 에 맡기고, 외부 개체 · DTD 는 끈다.
 *
 * JDK 만 쓰는 파일 하나다. {@code java SvgCheck.java <폴더>...} 로 바로 돈다 — 기동 스크립트가 Gradle 을 부르면
 * 떠 있는 서버의 jar 를 다시 쓰므로(CLAUDE.md §1) 이 방식으로 부른다. CLI 의 {@code svg} 명령도 같은 코드다.
 */
public final class SvgCheck {
    public record Problem(Path file, int line, String reason) {}

    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    private static final String XLINK_NS = "http://www.w3.org/1999/xlink";
    private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";
    private static final long MAX_BYTES = 1024L * 1024;
    private static final Set<String> SKIP_DIRS = Set.of("node_modules", ".next", "build", ".git");
    private static final Set<String> ELEMENTS =
            Set.of(
                    "svg", "g", "defs", "symbol", "use", "path", "rect", "circle", "ellipse", "line", "polyline",
                    "polygon", "text", "tspan", "title", "desc", "linearGradient", "radialGradient", "stop",
                    "clipPath", "mask");
    private static final List<String> BAD_VALUES =
            List.of("javascript:", "vbscript:", "data:", "expression(", "@import", "<script");
    private static final Pattern URL_REF = Pattern.compile("url\\((?!['\"]?#)");

    private SvgCheck() {}

    public static void main(String[] args) {
        System.exit(run(List.of(args)));
    }

    /** 종료 코드 — 0 통과 · 1 실패 */
    public static int run(List<String> dirs) {
        List<Path> roots = dirs.stream().map(Path::of).toList();
        if (roots.stream().noneMatch(Files::isDirectory)) {
            System.err.println("SVG 검사 실패 — 검사할 폴더가 없다: " + String.join(", ", dirs));
            return 1;
        }
        try {
            List<Path> files = svgFiles(roots);
            List<Problem> problems = new ArrayList<>();
            for (Path f : files) problems.addAll(check(f));
            if (!problems.isEmpty()) {
                for (Problem p : problems) System.err.println("  " + p.file() + ":" + p.line() + " " + p.reason());
                System.err.println("SVG 검사 실패 — " + problems.size() + "건");
                return 1;
            }
            System.out.println("SVG 검사 통과 — 파일 " + files.size() + "개");
            return 0;
        } catch (IOException e) {
            System.err.println("SVG 검사 실패 — 파일을 읽지 못했다: " + e.getMessage());
            return 1;
        }
    }

    private static List<Path> svgFiles(List<Path> roots) throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> s = Files.walk(root)) {
                s.filter(p -> isSvgName(p) && !skipped(root, p)).forEach(out::add);
            }
        }
        return out.stream().distinct().toList();
    }

    private static boolean isSvgName(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.endsWith(".svg") || n.endsWith(".svgz");
    }

    private static boolean skipped(Path root, Path p) {
        for (Path part : root.relativize(p)) if (SKIP_DIRS.contains(part.toString())) return true;
        return false;
    }

    public static List<Problem> check(Path file) throws IOException {
        String fileProblem = fileProblem(file);
        if (fileProblem != null) return List.of(new Problem(file, 0, fileProblem));
        byte[] bytes = Files.readAllBytes(file);
        String lower = new String(bytes, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        if (lower.contains("<!doctype") || lower.contains("<!entity")) {
            return List.of(new Problem(file, 0, "DOCTYPE · ENTITY 는 쓸 수 없다"));
        }
        List<Problem> problems = new ArrayList<>();
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        try {
            XMLStreamReader r = f.createXMLStreamReader(new ByteArrayInputStream(bytes));
            try {
                walk(file, r, problems);
            } finally {
                r.close();
            }
        } catch (XMLStreamException e) {
            problems.add(new Problem(file, e.getLocation() == null ? 0 : e.getLocation().getLineNumber(), "XML 로 읽을 수 없다"));
        }
        return problems;
    }

    private static String fileProblem(Path file) throws IOException {
        if (Files.isSymbolicLink(file)) return "심볼릭 링크는 쓸 수 없다";
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "일반 파일이 아니다";
        if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".svgz")) {
            return "압축 SVG(svgz)는 내용을 검사할 수 없어 쓸 수 없다";
        }
        return Files.size(file) > MAX_BYTES ? "1MB 를 넘는다" : null;
    }

    private static void walk(Path file, XMLStreamReader r, List<Problem> problems) throws XMLStreamException {
        boolean root = true;
        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
                problems.add(problem(file, r, "DTD · 개체 참조는 쓸 수 없다"));
            } else if (event == XMLStreamConstants.PROCESSING_INSTRUCTION) {
                problems.add(problem(file, r, "처리 명령은 쓸 수 없다"));
            } else if (event == XMLStreamConstants.START_ELEMENT) {
                if (root && !"svg".equals(r.getLocalName())) problems.add(problem(file, r, "최상위 요소가 svg 가 아니다"));
                root = false;
                element(file, r, problems);
            }
        }
        if (root) problems.add(new Problem(file, 0, "svg 요소가 없다"));
    }

    private static void element(Path file, XMLStreamReader r, List<Problem> problems) {
        if (!SVG_NS.equals(r.getNamespaceURI()) || !ELEMENTS.contains(r.getLocalName())) {
            problems.add(problem(file, r, "허용하지 않는 요소: " + r.getLocalName()));
        }
        for (int i = 0; i < r.getAttributeCount(); i++) {
            String ns = r.getAttributeNamespace(i) == null ? "" : r.getAttributeNamespace(i);
            String reason = attributeProblem(ns, r.getAttributeLocalName(i), r.getAttributeValue(i));
            if (reason != null) problems.add(problem(file, r, reason));
        }
    }

    private static String attributeProblem(String ns, String name, String value) {
        StringBuilder b = new StringBuilder();
        value.codePoints().filter(c -> !Character.isWhitespace(c) && !Character.isISOControl(c)).forEach(b::appendCodePoint);
        String compact = b.toString().toLowerCase(Locale.ROOT);
        if (name.toLowerCase(Locale.ROOT).startsWith("on")) return "이벤트 속성: " + name;
        if (!ns.isEmpty() && !ns.equals(XLINK_NS) && !ns.equals(XML_NS)) return "허용하지 않는 속성: " + name;
        if (name.equals("href") && !value.trim().startsWith("#")) return "href 는 같은 파일 안(#id)만 가리킬 수 있다";
        if (BAD_VALUES.stream().anyMatch(compact::contains)) return "위험한 값이 있다: " + name;
        if (URL_REF.matcher(compact).find()) return "url() 은 같은 파일 안(#id)만 가리킬 수 있다: " + name;
        return null;
    }

    private static Problem problem(Path file, XMLStreamReader r, String reason) {
        return new Problem(file, r.getLocation().getLineNumber(), reason);
    }
}
