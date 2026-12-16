package backoffice.archrules

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.EvaluationResult
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods

/**
 * 확장 파일(`<업무 패키지>.custom..`)이 공통 라이브러리를 거치지 않는 코드를 쓰면 빌드를 실패시킨다 (docs/14. 빌더 구조.md §4-5).
 * - `java.sql` · `JdbcTemplate` · 네이티브 SQL — 엔티티를 거치지 않는 저장(암호화 우회)
 * - 컨트롤러가 `String` · `Map` 으로 응답 — 마스킹을 거치지 않는 응답
 * - 직접 만든 스레드 · `@Async` — 요청 입구 밖의 변경(감사 우회)
 * - 암호 API(`javax.crypto` · `java.security`) — CBOM 에 없는 암호 (docs/15. 품질 검사.md §4-4)
 * 리플렉션 등으로 일부러 우회하는 코드는 잡지 못한다 — 리뷰에 맡긴다 (§4-6 · §4-7).
 */
object BackofficeRules {
    fun rules(base: String): List<ArchRule> {
        val custom = "$base.custom.."
        return listOf(
            noClasses()
                .that()
                .resideInAPackage(custom)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework.jdbc..")
                .because("엔티티를 거치지 않는 저장은 개인정보 암호화를 건너뛴다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            noClasses()
                .that()
                .resideInAPackage(custom)
                .should()
                .callMethodWhere(
                    DescribedPredicate.describe("네이티브 SQL") { c ->
                        c.target.name in setOf("createNativeQuery", "createNativeMutationQuery", "createNativeStatement") ||
                            (c.target.owner.name == "org.hibernate.Session" && c.target.name == "doWork")
                    },
                ).because("네이티브 SQL 은 엔티티를 거치지 않는다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            noMethods()
                .that()
                .areDeclaredInClassesThat()
                .resideInAPackage(custom)
                .should()
                .beAnnotatedWith("org.springframework.data.jpa.repository.NativeQuery")
                .orShould(
                    com.tngtech.archunit.lang.conditions.ArchConditions.beAnnotatedWith(
                        DescribedPredicate.describe("@Query(nativeQuery = true)") { a ->
                            a.rawType.name == "org.springframework.data.jpa.repository.Query" && a.get("nativeQuery").orElse(false) == true
                        },
                    ),
                ).because("네이티브 SQL 은 엔티티를 거치지 않는다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            methods()
                .that(controllerMethods(custom))
                .should()
                .haveRawReturnType(DescribedPredicate.not(rawResponse()))
                .because("컨트롤러는 DTO 로만 응답한다 — String · Map 은 마스킹을 거치지 않는다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            noClasses()
                .that()
                .resideInAPackage(custom)
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.Thread")
                .orShould()
                .dependOnClassesThat()
                .resideInAnyPackage("java.util.concurrent..")
                .because("직접 만든 스레드는 요청 입구 밖에서 DB 를 바꾼다 — 감사 로그를 건너뛴다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            noMethods()
                .that()
                .areDeclaredInClassesThat()
                .resideInAPackage(custom)
                .should()
                .beAnnotatedWith("org.springframework.scheduling.annotation.Async")
                .because("@Async 는 요청 입구 밖에서 DB 를 바꾼다 (docs/14. 빌더 구조.md §4-5)")
                .allowEmptyShould(true),
            noClasses()
                .that()
                .resideInAPackage(custom)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("javax.crypto..", "java.security..", "org.bouncycastle..")
                .because("암호는 공통 라이브러리 한 곳에서만 쓴다 — CBOM 이 사실과 달라진다 (docs/15. 품질 검사.md §4-4)")
                .allowEmptyShould(true),
        )
    }

    /** 업무 패키지를 읽어 규칙을 모두 검사한다 — 어긴 것을 모두 모아 한 번에 실패시킨다 */
    fun check(base: String) {
        val classes = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages(base)
        val failures = evaluate(base, classes).filter(EvaluationResult::hasViolation)
        if (failures.isNotEmpty()) {
            throw AssertionError("확장 파일 규칙 위반\n" + failures.joinToString("\n") { it.failureReport.toString() })
        }
    }

    fun evaluate(
        base: String,
        classes: JavaClasses,
    ): List<EvaluationResult> = rules(base).map { it.evaluate(classes) }

    private fun controllerMethods(custom: String) =
        DescribedPredicate.describe<JavaMethod>("custom 컨트롤러의 요청 처리 메서드") { m ->
            m.owner.packageName.let { p -> p.startsWith(custom.removeSuffix("..")) } &&
                (m.owner.isAnnotatedWith("org.springframework.web.bind.annotation.RestController") || inheritsHandler(m)) &&
                m.annotations.any { it.rawType.name.startsWith("org.springframework.web.bind.annotation.") && it.rawType.simpleName.endsWith("Mapping") }
        }

    private fun inheritsHandler(m: JavaMethod): Boolean = m.owner.isAnnotatedWith("org.springframework.stereotype.Controller")

    private fun rawResponse() =
        DescribedPredicate.describe<JavaClass>("String · Map") { c ->
            c.name == "java.lang.String" || c.isAssignableTo(Map::class.java) || c.name == "java.lang.CharSequence"
        }
}
