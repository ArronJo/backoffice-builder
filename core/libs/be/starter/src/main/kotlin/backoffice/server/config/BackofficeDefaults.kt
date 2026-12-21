package backoffice.server.config

import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource

/**
 * 공통 라이브러리가 정하는 Spring Boot 기본값 — 업무 프로젝트의 application.properties 보다 우선순위가 낮다.
 * 업무 Flyway 는 공통 표가 이미 있는 DB 에 올라가므로 baseline 0 에서 시작한다.
 */
class BackofficeDefaults : EnvironmentPostProcessor {
    override fun postProcessEnvironment(
        environment: ConfigurableEnvironment,
        application: SpringApplication,
    ) {
        environment.propertySources.addLast(
            MapPropertySource(
                "backoffice-defaults",
                mapOf(
                    "spring.flyway.baseline-on-migrate" to "true",
                    "spring.flyway.baseline-version" to "0",
                    "spring.jpa.open-in-view" to "false",
                    "spring.jpa.hibernate.ddl-auto" to "none",
                    "spring.jpa.database-platform" to "org.hibernate.community.dialect.SQLiteDialect",
                    "spring.main.banner-mode" to "off",
                    "server.error.whitelabel.enabled" to "false",
                    // 백엔드는 같은 장비의 화면 서버에서만 받는다. 운영에서는 화면 서버 앞에 본문을 다 받은 뒤 넘기는 프록시를 둔다 —
                    // 느린 본문(Slowloris)은 앱 안에서 막으면 화면 서버 뒤 모든 사용자가 한 주소로 보여 전체가 막힌다 (보안 스캔 F5, 사용자 결정 2026-12-21, docs/25. 배포.md §6)
                    "server.address" to "127.0.0.1",
                    // 읽기 · 쓰기 한 번의 기다림 상한(톰캣 기본 60초)을 명시한다
                    "server.tomcat.connection-timeout" to "20s",
                    "server.server-header" to "",
                    // 업로드 — 파일 하나 30MB. 임계값이 상한보다 커서 평문이 임시 파일로 디스크에 내려가지 않는다 (docs/21. 파일 저장.md §3-4 · §5)
                    "spring.servlet.multipart.max-file-size" to "30MB",
                    "spring.servlet.multipart.max-request-size" to "31MB",
                    "spring.servlet.multipart.file-size-threshold" to "32MB",
                    // 본문은 부를 때만 읽는다 — 미리 읽으면 /api/ 밖 주소(IP 허용 목록 · 업로드 자리를 지나지 않는다)로 보낸 multipart 도 메모리에 올라간다
                    "spring.servlet.multipart.resolve-lazily" to "true",
                    "server.tomcat.max-swallow-size" to "32MB",
                    // 부품 머리글 — 파일 이름 200자(한글이면 UTF-8 600바이트)가 들어가야 한다. 톰캣 기본 512바이트로는 한글 150자부터 거절된다
                    "server.tomcat.max-part-header-size" to "2KB",
                    // 구조화 로그(JSON)는 쓰지 않는다 — 마스킹 변환기를 지나지 않는다 (docs/07. 개인정보 처리.md §2-8)
                    "logging.structured.format.console" to "",
                    "logging.structured.format.file" to "",
                ),
            ),
        )
    }
}
