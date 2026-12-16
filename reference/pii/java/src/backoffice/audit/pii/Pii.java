package backoffice.audit.pii;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 필드는 개인정보다. 감사 로그에 남길 때 종류별 규칙으로 가린다 (docs/09. 감사 로그/01. 요구사항.md §2-9).
 * 붙이지 않은 필드는 그대로 남는다 — 단 값에서 개인정보 패턴이 보이면 `<개인정보>` 로 바뀐다 (docs/09. 감사 로그/01. 요구사항.md §2-7).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Pii {
    PiiType value();
}
