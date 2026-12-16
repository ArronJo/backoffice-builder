// 빌더 저장소 구조: docs/14. 빌더 구조.md §5-1
rootProject.name = "backoffice-core"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(
    "libs:be:platform",
    "libs:be:pii",
    "libs:be:crypto",
    "libs:be:audit-chain",
    "libs:be:logging",
    "libs:be:starter",
    "libs:be:archrules",
    "cli",
)

// 업무 서버 — 저장소 최상위 server/ 의 BE (docs/14. 빌더 구조.md §5-1)
include(":server")
project(":server").projectDir = file("../server/be")
