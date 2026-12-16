// 확장 파일(custom/)의 정책 우회를 빌드에서 막는 ArchUnit 규칙 — docs/14. 빌더 구조.md §4-5 · docs/15. 품질 검사.md §2-2
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(platform(libs.jackson2.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    api(libs.archunit)
    compileOnly("org.springframework:spring-web")
    compileOnly("org.springframework:spring-context")
    compileOnly("org.springframework.data:spring-data-jpa")
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation("org.springframework:spring-web")
    testImplementation("org.springframework:spring-context")
    testImplementation("org.springframework:spring-jdbc")
    testRuntimeOnly(libs.junit.platform.launcher)
}
