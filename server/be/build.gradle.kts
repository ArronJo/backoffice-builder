// 업무 프로젝트 예 — 정의 파일(../definitions)로 만든 코드 + 공통 라이브러리 (docs/14. 빌더 구조.md §5-1)
// 빌더 저장소 안에서 돌린다 — 실제 업무 저장소는 project(...) 대신 사내 Maven 의 고정 버전을 쓴다 (§5-2-4, 빌더가 만드는 be/build.gradle.kts)
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

plugins {
    // 운영 묶음(bin 실행 스크립트 + lib jar) — Gradle 기본 플러그인이라 새 의존성이 없다 (docs/25. 배포.md §2)
    application
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.jpa)
}

dependencies {
    implementation(project(":libs:be:starter"))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(testFixtures(project(":libs:be:starter")))
    // 확장 파일 규칙 (docs/14. 빌더 구조.md §4-5)
    testImplementation(project(":libs:be:archrules"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly(libs.junit.platform.launcher)
}

// 제품 이름 · 버전 · 빌드 시각 — Spring Boot 가 classpath 의 META-INF/build-info.properties 를 BuildProperties 로 읽어 도움말 화면에 보인다 (docs/16. 화면.md §1-24)
// 빌드 시각은 jar 의 Implementation-Version 에 붙는 빌드 메타데이터(한국 시간 yyMMddHHmmss, docs/14. 빌더 구조.md §5-4-2)와 같은 값이다
val buildInfo =
    tasks.register<WriteProperties>("buildInfo") {
        val stamp = rootProject.extra["buildStamp"] as String
        destinationFile = layout.buildDirectory.file("build-info/META-INF/build-info.properties")
        property("build.name", "com.snc.backoffice")
        property("build.version", project.version.toString())
        property(
            "build.time",
            LocalDateTime
                .parse(stamp, DateTimeFormatter.ofPattern("yyMMddHHmmss"))
                .atZone(ZoneId.of("Asia/Seoul"))
                .toInstant()
                .toString(),
        )
    }
sourceSets.main {
    resources.srcDir(files(layout.buildDirectory.dir("build-info")).builtBy(buildInfo))
}

val cli = configurations.create("builderCli")
dependencies { cli(project(":cli")) }

fun generateArgs(cmd: String) = listOf(cmd, file("../definitions").path, file("..").path, "com.snc.backoffice")

// ./gradlew :server:generate — 정의대로 만든다 (§5-3-1)
tasks.register<JavaExec>("generate") {
    group = "backoffice"
    classpath = cli
    mainClass.set("backoffice.cli.MainKt")
    args(generateArgs("generate"))
    jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
}

// 다시 만들어 보고 저장소와 다르면 빌드를 실패시킨다 (§3-4 · §5-3-3)
val checkGenerated =
    tasks.register<JavaExec>("checkGenerated") {
        group = "verification"
        classpath = cli
        mainClass.set("backoffice.cli.MainKt")
        args(generateArgs("check"))
        jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
    }
tasks.named("check") { dependsOn(checkGenerated) }

// SVG 는 스크립트를 담을 수 있다 — 허용 목록 밖이면 빌드 · 기동을 멈춘다 (docs/15. 품질 검사.md §8)
val checkSvg =
    tasks.register<Exec>("checkSvg") {
        group = "verification"
        // JDK 로 소스 파일을 바로 돌린다 — 공통 라이브러리 jar 를 다시 만들지 않아 떠 있는 서버를 건드리지 않는다
        commandLine(
            "${System.getProperty("java.home")}/bin/java",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            rootProject.file("cli/src/main/java/backoffice/cli/SvgCheck.java").path,
            file("../fe/src").path,
            file("../fe/public").path,
        )
    }
tasks.named("check") { dependsOn(checkSvg) }

// 업무 서버를 띄운다 — 작업 폴더는 server (logs/ 가 여기 생긴다. 키 · DB · DB 백업은 저장소 최상위 keys/ · data/ · backups/. Git 에 넣지 않는다)
tasks.register<JavaExec>("runServer") {
    dependsOn(checkSvg)
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.snc.backoffice.ApplicationKt")
    workingDir = file("..")
    jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
}

// 비상 — primary-owner 재설정. 키를 읽지 않는다 (docs/05. 계정 그룹.md §3-2-1)
tasks.register<JavaExec>("resetPrimaryOwner") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.ResetPrimaryOwner")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 저장소 최상위 data/backoffice.db, 다른 곳이면 -Pdb=<경로>
    args(providers.gradleProperty("db").getOrElse(file("../../data/backoffice.db").path))
}

// 비상 — primary-owner 잠금만 풀기 (비밀번호 그대로). 키를 읽지 않는다 (docs/05. 계정 그룹.md §3-2-2)
tasks.register<JavaExec>("unlockPrimaryOwner") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.UnlockPrimaryOwner")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 저장소 최상위 data/backoffice.db, 다른 곳이면 -Pdb=<경로>
    args(providers.gradleProperty("db").getOrElse(file("../../data/backoffice.db").path))
}

// 비상 — 차단 IP 풀기. 관리자 자신의 IP 가 막혀 화면으로 풀 수 없을 때. 키를 읽지 않는다 (docs/01. 접근 통제.md §2-7)
tasks.register<JavaExec>("unblockIp") {
    group = "backoffice"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("backoffice.server.cli.UnblockIp")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // DB 파일 — 기본은 저장소 최상위 data/backoffice.db, 다른 곳이면 -Pdb=<경로>. 풀 IP 는 -Pip=<IP>
    args(providers.gradleProperty("db").getOrElse(file("../../data/backoffice.db").path), providers.gradleProperty("ip").getOrElse(""))
}

// 운영 묶음 — ./gradlew :server:installDist → be/build/install/server/{bin,lib}. 배포 스크립트(server/bin/release.sh)가 releases/ 로 옮긴다 (docs/25. 배포.md §2)
application {
    mainClass.set("com.snc.backoffice.ApplicationKt")
    applicationDefaultJvmArgs = listOf("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}
