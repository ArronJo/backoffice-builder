# 업무 서버 버전 — 정확히 고정한다. 범위 버전 · SNAPSHOT 은 쓰지 않는다 (docs/14. 빌더 구조.md §5-2-4)
# 공통 라이브러리는 platform 의 버전 하나만 적는다 (§5-2-2). 나머지 도구 버전 근거: docs/15. 품질 검사.md §6
[versions]
backoffice = "${builderVersion}"
kotlin = "2.4.21"
spotless = "8.11.0"
ktlint = "1.8.0"
cyclonedx-gradle = "3.6.1"
detekt = "1.23.8"

[libraries]
backoffice-platform = { module = "backoffice:platform", version.ref = "backoffice" }
backoffice-starter = { module = "backoffice:starter" }
backoffice-archrules = { module = "backoffice:archrules" }
backoffice-cli = { module = "backoffice:cli" }
spring-boot-starter-test = { module = "org.springframework.boot:spring-boot-starter-test" }
junit-bom = { module = "org.junit:junit-bom" }
junit-platform-launcher = { module = "org.junit.platform:junit-platform-launcher" }
detekt-cli = { module = "io.gitlab.arturbosch.detekt:detekt-cli", version.ref = "detekt" }

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-spring = { id = "org.jetbrains.kotlin.plugin.spring", version.ref = "kotlin" }
kotlin-jpa = { id = "org.jetbrains.kotlin.plugin.jpa", version.ref = "kotlin" }
spotless = { id = "com.diffplug.spotless", version.ref = "spotless" }
cyclonedx = { id = "org.cyclonedx.bom", version.ref = "cyclonedx-gradle" }
