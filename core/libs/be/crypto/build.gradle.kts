// 암호 — 알고리즘 이름 · 암호 API 는 이 모듈 한 곳에만 둔다 (docs/15. 품질 검사.md §4-3 · §4-4)
// Argon2id 는 spring-security-crypto + BouncyCastle, 나머지는 JDK 25 기본 기능 (docs/13. 기술 스택.md §1-10)
plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(platform(libs.jackson2.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    implementation(libs.jackson.databind)
    // Argon2PasswordEncoder 는 pom 에 실행 의존성이 없지만 commons-logging 을 부르고 BouncyCastle 이 있어야 돈다 — 필수로 적는다
    implementation(libs.spring.security.crypto)
    implementation(libs.commons.logging)
    implementation(libs.bcprov)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
