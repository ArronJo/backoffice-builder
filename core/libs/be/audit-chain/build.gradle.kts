// 감사 로그 체인 해시 — docs/09. 감사 로그/02. 레코드.md §4. HMAC 은 crypto 모듈 한 곳을 쓴다 (docs/15. 품질 검사.md §4-3)
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":libs:be:crypto"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
