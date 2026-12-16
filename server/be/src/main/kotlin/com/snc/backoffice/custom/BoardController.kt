package com.snc.backoffice.custom

import com.snc.backoffice.generated.BoardControllerBase
import com.snc.backoffice.generated.BoardRepository
import org.springframework.web.bind.annotation.RestController

/**
 * 게시판 — 확장 파일. 빌더가 한 번만 만들고 다시 손대지 않는다 (docs/14. 빌더 구조.md §3-1).
 * 바꿀 메서드만 덮어쓴다. 공통 라이브러리를 거치지 않는 DB 쓰기 · 문자열 응답 · 직접 만든 스레드는 빌드가 막는다 (§4-5).
 */
@RestController
class BoardController(
    repo: BoardRepository,
) : BoardControllerBase(repo)
