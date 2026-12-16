package com.snc.backoffice

import backoffice.server.auth.MinRole
import backoffice.server.web.BackofficeApi
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** 시험 전용 서비스 API — 차단이 실제 처리기 앞에서 막는지 본다 (docs/22. 공지사항.md §5) */
@RestController
class ServicePingController {
    @BackofficeApi(minRole = [MinRole.USER])
    @PostMapping("/api/service/ping")
    fun ping() = mapOf("ok" to "true")
}
