package backoffice.cli

import com.pinterest.ktlint.rule.engine.api.Code
import com.pinterest.ktlint.rule.engine.api.EditorConfigOverride
import com.pinterest.ktlint.rule.engine.api.KtLintRuleEngine
import com.pinterest.ktlint.rule.engine.core.api.AutocorrectDecision
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.CODE_STYLE_PROPERTY
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.CodeStyleValue
import com.pinterest.ktlint.rule.engine.core.api.editorconfig.MAX_LINE_LENGTH_PROPERTY
import com.pinterest.ktlint.ruleset.standard.StandardRuleSetProvider
import java.nio.file.Path

/**
 * 생성한 Kotlin 을 업무 프로젝트의 CI 형식 검사(Spotless + ktlint 1.8.0)와 같은 엔진 · 같은 설정으로 맞춘다 —
 * 생성 코드가 처음부터 검사를 통과한다 (docs/15. 품질 검사.md §2-1 · docs/13. 기술 스택.md §1-20).
 * 설정은 생성하는 `.editorconfig` 와 같다 — [MAX_LINE] · ktlint_official.
 */
object KotlinFormat {
    const val MAX_LINE = 180

    private val engine by lazy {
        KtLintRuleEngine(
            ruleProviders = StandardRuleSetProvider().getRuleProviders(),
            editorConfigOverride =
                EditorConfigOverride.from(
                    MAX_LINE_LENGTH_PROPERTY to MAX_LINE,
                    CODE_STYLE_PROPERTY to CodeStyleValue.ktlint_official,
                ),
        )
    }

    /** @return 맞춘 코드. 고칠 수 없는 위반이 남으면 예외 — 생성 틀을 고쳐야 한다 */
    fun format(
        name: String,
        code: String,
    ): String {
        val path = Path.of(name)
        val out = engine.format(Code.fromSnippetWithPath(code, path)) { AutocorrectDecision.ALLOW_AUTOCORRECT }
        val left = mutableListOf<String>()
        engine.lint(Code.fromSnippetWithPath(out, path)) { e -> left += "${e.line}:${e.col} ${e.ruleId.value} ${e.detail}" }
        check(left.isEmpty()) { "생성한 $name 에 형식 위반이 남았다 — 생성 틀을 고친다\n${left.joinToString("\n")}" }
        return out
    }
}
