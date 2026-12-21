// 공통 라이브러리 BE 의 Spring Boot 부분 — 업무 프로젝트는 이 의존성 하나로 정책이 걸린다 (docs/14. 빌더 구조.md §1-2 · §4)
plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
}

dependencies {
    api(platform(libs.spring.boot.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    api(platform(libs.jackson2.bom))
    api(project(":libs:be:pii"))
    api(project(":libs:be:crypto"))
    api(project(":libs:be:audit-chain"))
    api(project(":libs:be:logging"))
    api(libs.spring.boot.starter.web)
    api(libs.spring.boot.starter.data.jpa)
    api(libs.spring.boot.flyway)
    api(libs.flyway.core)
    api(libs.sqlite.jdbc)
    api(libs.hibernate.community.dialects)
    api(libs.jackson.module.kotlin)
    api(libs.kotlin.reflect)
    implementation(libs.jackson.dataformat.csv)
    implementation(libs.spring.security.web)
    implementation(libs.bucket4j)
    implementation(libs.yauaa)
    implementation(libs.tika.core)
    implementation(libs.pdfbox)
    implementation(libs.commons.compress)
    implementation(libs.mime4j.core)
    implementation(libs.xz)

    testFixturesApi(testFixtures(project(":libs:be:crypto")))
    testFixturesApi(libs.spring.boot.starter.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}
