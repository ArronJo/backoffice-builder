// 업무 서버 — 빌더가 한 번만 만든다 (docs/14. 빌더 구조.md §5-1). 정의 파일: ../definitions
import java.time.Instant

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.jpa)
    alias(libs.plugins.spotless)
    alias(libs.plugins.cyclonedx)
}

// 업무 서버 버전 — Semantic Versioning, 사람이 정한다 (docs/14. 빌더 구조.md §5-4). 도움말 화면에 x.y.z 로 보인다
version = "0.1.0"

kotlin {
    jvmToolchain(25)
    compilerOptions {
        // 컴파일 경고는 오류다 (docs/15. 품질 검사.md §2-1)
        allWarningsAsErrors.set(true)
        javaParameters.set(true)
    }
}

dependencies {
    implementation(platform(libs.backoffice.platform))
    implementation(libs.backoffice.starter)
    testImplementation(platform(libs.backoffice.platform))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(testFixtures(libs.backoffice.starter))
    // 확장 파일 규칙 (docs/14. 빌더 구조.md §4-5)
    testImplementation(libs.backoffice.archrules)
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
}

// 형식 — Spotless + ktlint (docs/15. 품질 검사.md §2-1). 규칙은 저장소 최상위 .editorconfig
spotless {
    kotlin {
        target("src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}

// 코드 규칙 — detekt. 1.23.8 은 JDK 25 에서 돌지 않아 분석만 JDK 21 로 돌린다 (docs/15. 품질 검사.md §2-1 · §6-9)
val detektCli = configurations.create("detektCli")
dependencies { detektCli(libs.detekt.cli) }
val detekt =
    tasks.register<JavaExec>("detekt") {
        group = "verification"
        classpath = detektCli
        mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
        args("--input", listOf("src/main/kotlin", "src/test/kotlin").map(::file).filter { it.exists() }.joinToString(","))
        args("--config", file("config/detekt.yml").path, "--build-upon-default-config", "--jvm-target", "21")
    }
tasks.named("check") { dependsOn(detekt) }

// 제품 이름 · 버전 · 빌드 시각 — Spring Boot 가 classpath 의 META-INF/build-info.properties 를 BuildProperties 로 읽어 도움말 화면에 보인다 (docs/16. 화면.md §1-24)
val buildInfo =
    tasks.register<WriteProperties>("buildInfo") {
        destinationFile = layout.buildDirectory.file("build-info/META-INF/build-info.properties")
        property("build.name", "${pkg}")
        property("build.version", project.version.toString())
        property("build.time", Instant.now().toString())
    }
sourceSets.main {
    resources.srcDir(files(layout.buildDirectory.dir("build-info")).builtBy(buildInfo))
}

val builderCli = configurations.create("builderCli")
dependencies {
    builderCli(platform(libs.backoffice.platform))
    builderCli(libs.backoffice.cli)
}

fun cliArgs(cmd: String) = listOf(cmd, file("../definitions").path, file("..").path, "${pkg}")

// ./gradlew generate — 정의대로 만든다 (docs/14. 빌더 구조.md §5-3-1)
tasks.register<JavaExec>("generate") {
    group = "backoffice"
    classpath = builderCli
    mainClass.set("backoffice.cli.MainKt")
    args(cliArgs("generate"))
    jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
}

// 다시 만들어 보고 저장소와 다르면 빌드를 실패시킨다 (§3-4 · §5-3-3)
val checkGenerated =
    tasks.register<JavaExec>("checkGenerated") {
        group = "verification"
        classpath = builderCli
        mainClass.set("backoffice.cli.MainKt")
        args(cliArgs("check"))
        jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
    }
tasks.named("check") { dependsOn(checkGenerated) }

// SVG 는 스크립트를 담을 수 있다 — 허용 목록 밖이면 빌드 · 기동을 멈춘다 (docs/15. 품질 검사.md §8)
val checkSvg =
    tasks.register<JavaExec>("checkSvg") {
        group = "verification"
        classpath = builderCli
        mainClass.set("backoffice.cli.MainKt")
        args("svg", file("../fe/src").path, file("../fe/public").path)
        jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
    }
tasks.named("check") { dependsOn(checkSvg) }

// CBOM — 공통 라이브러리의 암호 알고리즘 목록 (docs/15. 품질 검사.md §4-2). build/reports/cbom/cbom.json
val cbom =
    tasks.register<JavaExec>("cbom") {
        group = "reporting"
        classpath = builderCli
        mainClass.set("backoffice.cli.MainKt")
        args("cbom", layout.buildDirectory.file("reports/cbom/cbom.json").get().asFile.path)
    }

// `./gradlew build` 가 SBOM · CBOM 도 만든다 — 경로: docs/19. 산출물 경로.md
tasks.named("build") { dependsOn("cyclonedxBom", cbom) }

// 업무 서버를 띄운다 — 작업 폴더는 저장소 최상위 (keys/ · data/ · logs/ · backups/ 가 여기 있다. Git 에 넣지 않는다)
tasks.register<JavaExec>("run") {
    dependsOn(checkSvg)
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("${pkg}.ApplicationKt")
    workingDir = file("..")
    jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
}

// 비상 — primary-owner 재설정. 키를 읽지 않는다 (docs/05. 계정 그룹.md §3-2-1)
tasks.register<JavaExec>("resetPrimaryOwner") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.ResetPrimaryOwner")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 data/backoffice.db, 다른 곳이면 -Pdb=<경로>
    args(providers.gradleProperty("db").getOrElse(file("../data/backoffice.db").path))
}

// 비상 — primary-owner 잠금만 풀기 (비밀번호 그대로). 키를 읽지 않는다 (docs/05. 계정 그룹.md §3-2-2)
tasks.register<JavaExec>("unlockPrimaryOwner") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.UnlockPrimaryOwner")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 data/backoffice.db, 다른 곳이면 -Pdb=<경로>
    args(providers.gradleProperty("db").getOrElse(file("../data/backoffice.db").path))
}

// 비상 — 차단 IP 풀기. 관리자 자신의 IP 가 막혀 화면으로 풀 수 없을 때. 키를 읽지 않는다 (docs/01. 접근 통제.md §2-7)
tasks.register<JavaExec>("unblockIp") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.UnblockIp")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 data/backoffice.db, 다른 곳이면 -Pdb=<경로>. 풀 IP 는 -Pip=<IP>
    args(providers.gradleProperty("db").getOrElse(file("../data/backoffice.db").path), providers.gradleProperty("ip").getOrElse(""))
}

// 복구 — DB 백업 풀기, 키 관리자 (docs/12. 백업.md §2-5)
tasks.register<JavaExec>("restoreBackup") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.RestoreBackup")
    workingDir = file("..")
    args(providers.gradleProperty("file").orElse("").get(), providers.gradleProperty("key").orElse("").get(), providers.gradleProperty("out").orElse("").get())
}
