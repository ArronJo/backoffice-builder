// 빌더 CLI — 정의 파일(YAML)을 읽어 BE · FE 코드를 만든다 (docs/14. 빌더 구조.md §2-3 · §5-3).
// generate · check · licenses · oss · cbom. 쓰는 라이브러리는 §5-3-7 의 표다
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(platform(libs.jackson2.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    implementation(platform(libs.jackson3.bom))
    // @Pii 종류는 BE 라이브러리의 PiiType 을 직접 읽는다 (§5-3-2). CBOM 의 원천은 crypto 의 알고리즘 목록 (15 §4-3)
    implementation(project(":libs:be:pii"))
    implementation(project(":libs:be:crypto"))
    implementation(libs.jackson.databind)
    implementation(libs.jackson.dataformat.yaml)
    implementation(libs.json.schema.validator)
    implementation(libs.freemarker)
    implementation(libs.ktlint.rule.engine)
    implementation(libs.ktlint.ruleset.standard)
    implementation(libs.cyclonedx.core)
    // ktlint · 스키마 검사기가 slf4j 로 찍는다 — CLI 출력에는 필요 없다
    runtimeOnly("org.slf4j:slf4j-nop")
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass = "backoffice.cli.MainKt"
    applicationName = "cli"
    applicationDefaultJvmArgs = listOf("--sun-misc-unsafe-memory-access=allow")
}

// 스키마 · 생성 틀은 빌더 저장소의 schema/ · templates/ 에 있는 우리 파일만 쓴다 (§5-3-6 · §5-3-7-3) — jar 안에 넣는다
tasks.processResources {
    from(rootProject.file("schema")) { into("backoffice/schema") }
    from(rootProject.file("templates")) { into("backoffice/templates") }
    from(rootProject.file("config")) { into("backoffice/config") }
    inputs.property("version", project.version)
    filesMatching("backoffice/builder.properties") { expand("version" to project.version) }
}
