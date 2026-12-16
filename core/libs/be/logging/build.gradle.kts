// 서버 로그 마스킹 — Logback 변환기 · 기동 자체 점검 (docs/07. 개인정보 처리.md §2, 참고 코드 reference/log-masking/)
// Logback 은 EPL-2.0 으로 쓴다 (reference/log-masking/00. README.md §2)
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(platform(libs.jackson2.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    api(project(":libs:be:pii"))
    api(libs.logback.classic)
    api(libs.slf4j.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
