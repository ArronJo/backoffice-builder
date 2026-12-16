// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3)
package com.snc.backoffice.generated

import backoffice.archrules.BackofficeRules
import org.junit.jupiter.api.Test

/** 확장 파일(custom/)이 공통 라이브러리를 거치지 않는 코드를 쓰면 빌드를 실패시킨다 (docs/14. 빌더 구조.md §4-5) */
class ArchitectureTest {
    @Test
    fun `확장 파일은 공통 라이브러리를 거친다`() {
        BackofficeRules.check("com.snc.backoffice")
    }
}
