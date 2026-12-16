// 개인정보 표시(@Pii) · 마스킹 · 응답 JSON 마스킹 — docs/07 · docs/08 · docs/09/01 §2
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(platform(libs.jackson2.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    api(libs.jackson.databind)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation("org.junit.jupiter:junit-jupiter-params")
    testImplementation(libs.jackson.module.kotlin)
    testRuntimeOnly(libs.junit.platform.launcher)
}
