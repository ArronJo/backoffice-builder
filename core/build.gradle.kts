// 빌더 저장소 공통 빌드 설정 — docs/14. 빌더 구조.md §5
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    base
    alias(libs.plugins.cyclonedx)
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.jpa) apply false
}

// 버전 x.y.z 는 gradle.properties 한 곳에만 적는다 (docs/14. 빌더 구조.md §5-4-3). 형식이 틀리면 빌드를 멈춘다
require(Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$""").matches(version.toString())) {
    "gradle.properties 의 version 이 x.y.z 형식이 아니다: $version"
}

// 빌드 메타데이터 — 한국 시간 yyMMddHHmmss (docs/14. 빌더 구조.md §5-4-2). 버전 비교에는 쓰이지 않는다
// 배포 스크립트는 -PbuildStamp 로 넘긴다 — 산출물 폴더 이름(releases/<x.y.z+빌드>)과 jar 의 값이 같아야 한다 (docs/25. 배포.md §2)
val buildStamp: String =
    providers.gradleProperty("buildStamp").orNull?.also {
        require(Regex("""^\d{12}$""").matches(it)) { "buildStamp 는 yyMMddHHmmss 12자리여야 한다: $it" }
    } ?: java.time.format.DateTimeFormatter
        .ofPattern("yyMMddHHmmss")
        .withZone(java.time.ZoneId.of("Asia/Seoul"))
        .format(java.time.Instant.now())
extra["buildStamp"] = buildStamp

subprojects {
    group = "backoffice"
    version = rootProject.version

    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            // JDK: docs/13. 기술 스택.md §1-5
            toolchain {
                languageVersion = JavaLanguageVersion.of(25)
                vendor = JvmVendorSpec.ADOPTIUM
            }
        }
        tasks.named<Jar>("jar") {
            manifest {
                attributes(
                    "Implementation-Title" to project.path,
                    "Implementation-Version" to "${project.version}+$buildStamp",
                )
            }
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            jvmArgs("--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED")
            // 시험 서버(Spring 문맥)마다 User-Agent 해석기(yauaa)를 올린다 — 기본 512MB 로는 모자라다 (2026-11-24 OutOfMemoryError)
            // 시험 클래스(문맥)가 일곱으로 늘어 1g 도 모자라다 (2026-12-09 PentestRound3Test 를 더한 뒤 OutOfMemoryError)
            maxHeapSize = "2g"
            // 시험 클래스마다 @DynamicPropertySource 가 달라 문맥을 나눠 쓰지 않는다 — 기본(32개)대로 모두 띄워 두면 클래스가 늘 때마다 힙이 모자라다
            // (2026-12-15 열넷째 클래스에서 OutOfMemoryError). 둘만 두고 다 쓴 문맥은 닫는다
            systemProperty("spring.test.context.cache.maxSize", "2")
            // 시험 서버의 로그는 빌드 폴더에 — 로그 설정은 시험의 @DynamicPropertySource 보다 먼저 읽혀 기본값(작업 폴더의 logs/)으로 쓰였다.
            // 그 로그에는 등록 임시번호가 남는다 (2026-12-11)
            systemProperty("backoffice.log.dir", layout.buildDirectory.dir("test-logs").get().asFile.path)
        }
    }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions {
                jvmTarget = JvmTarget.JVM_25
                // 컴파일 경고는 오류다 — docs/15. 품질 검사.md §2-1
                allWarningsAsErrors = true
                javaParameters = true
                freeCompilerArgs.add("-Xjsr305=strict")
            }
        }
    }
}

// 사내 Maven 에 버전을 붙여 배포한다 — 주소는 -PbackofficeRepoUrl (docs/14. 빌더 구조.md §5-2-1, docs/18. 업무 프로젝트 시작.md §1)
// 공통 라이브러리 BE 모듈 · platform(BOM) · CLI 를 같은 버전으로 낸다. 업무 서버(:server)는 내지 않는다
val published = setOf("platform", "pii", "crypto", "audit-chain", "logging", "starter", "archrules", "cli")
subprojects {
    if (name !in published) return@subprojects
    apply(plugin = "maven-publish")
    afterEvaluate {
        extensions.configure<PublishingExtension> {
            publications {
                create<MavenPublication>("backoffice") {
                    artifactId = project.name
                    from(components[if (project.name == "platform") "javaPlatform" else "java"])
                    // 사내 전용 표시 — 업무 저장소의 SBOM 이 이 POM 에서 라이선스를 읽는다 (docs/15. 품질 검사.md §4-7, 값: cli 의 Boms.INTERNAL_LICENSE)
                    pom { licenses { license { name.set("LicenseRef-Backoffice-Internal") } } }
                }
            }
            repositories {
                providers.gradleProperty("backofficeRepoUrl").orNull?.let { url -> maven { this.url = uri(url) } }
            }
        }
        plugins.withType<JavaPlugin> { extensions.configure<JavaPluginExtension> { withSourcesJar() } }
    }
}

// SBOM — 배포물이 쓰는 패키지 · 버전 · 라이선스 (docs/15. 품질 검사.md §4-1). 라이선스 원문을 넣는다 — 오픈소스 고지(§4-5)가 쓴다
allprojects {
    tasks.withType<org.cyclonedx.gradle.CyclonedxDirectTask>().configureEach {
        includeLicenseText = true
        includeConfigs = listOf("runtimeClasspath")
    }
}
tasks.cyclonedxBom {
    includeLicenseText = true
}

// 형식 — Spotless + ktlint (docs/15. 품질 검사.md §2-1). 규칙은 .editorconfig. `./gradlew spotlessApply` 로 맞춘다
subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        apply(plugin = "com.diffplug.spotless")
        extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
            kotlin {
                target("src/**/*.kt")
                ktlint(rootProject.libs.versions.ktlint.get())
            }
            kotlinGradle {
                target("*.gradle.kts")
                ktlint(rootProject.libs.versions.ktlint.get())
            }
        }
    }
}

// 코드 규칙 — detekt (docs/15. 품질 검사.md §2-1 · §5-1). 1.23.8 은 JDK 25 에서 돌지 않아 분석만 JDK 21 로 돌린다 (§6-9)
val detektCli: Configuration = configurations.create("detektCli")
dependencies { detektCli(libs.detekt.cli) }
subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        val detekt =
            tasks.register<JavaExec>("detekt") {
                group = "verification"
                description = "detekt 코드 규칙 검사 (JDK 21)"
                classpath = rootProject.configurations["detektCli"]
                mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
                javaLauncher.set(project.extensions.getByType<JavaToolchainService>().launcherFor { languageVersion = JavaLanguageVersion.of(21) })
                val inputs = listOf("src/main/kotlin", "src/test/kotlin", "src/testFixtures/kotlin").map(::file).filter { it.exists() }
                this.inputs.files(inputs).withPropertyName("sources")
                this.inputs.file(rootProject.file("config/detekt.yml"))
                args(
                    "--input",
                    inputs.joinToString(","),
                    "--config",
                    rootProject.file("config/detekt.yml").path,
                    "--build-upon-default-config",
                    "--jvm-target",
                    "21",
                )
            }
        tasks.named("check") { dependsOn(detekt) }
    }
}

// CBOM — 공통 라이브러리의 암호 알고리즘 목록으로 만든다 (docs/15. 품질 검사.md §4-2). 경로: docs/19. 산출물 경로.md
tasks.register<JavaExec>("cbom") {
    group = "reporting"
    description = "CBOM 을 build/reports/cbom/cbom.json 에 쓴다"
    val out = layout.buildDirectory.file("reports/cbom/cbom.json")
    classpath = project(":cli").extensions.getByType<SourceSetContainer>()["main"].runtimeClasspath
    mainClass.set("backoffice.cli.MainKt")
    args("cbom", out.get().asFile.path)
    outputs.file(out)
}

// 빌더 모듈끼리는 POM 을 거치지 않아 SBOM 에 라이선스가 비므로 사내 전용 표시를 붙인다 (docs/15. 품질 검사.md §4-7)
val sbomInternal =
    tasks.register<JavaExec>("sbomInternal") {
        group = "reporting"
        description = "SBOM 의 backoffice 모듈에 사내 전용 표시를 붙인다"
        classpath = project(":cli").extensions.getByType<SourceSetContainer>()["main"].runtimeClasspath
        mainClass.set("backoffice.cli.MainKt")
        args("internal", layout.buildDirectory.file("reports/cyclonedx/bom.json").get().asFile.path, "backoffice")
    }
tasks.cyclonedxBom { finalizedBy(sbomInternal) }

// `./gradlew build` 가 SBOM · CBOM 도 만든다 — 경로: docs/19. 산출물 경로.md
tasks.build { dependsOn(tasks.cyclonedxBom, "cbom") }
