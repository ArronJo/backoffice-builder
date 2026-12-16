// 업무 서버 — 빌더가 한 번만 만든다. 공통 라이브러리 · 외부 라이브러리는 사내 Maven 에서 받는다 (docs/14. 빌더 구조.md §5-2-1, 망분리)
// 사내 Maven 주소는 gradle.properties 의 backofficeRepoUrl (docs/18. 업무 프로젝트 시작.md §2-4)
pluginManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("backofficeRepoUrl").get()) }
    }
}

dependencyResolutionManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("backofficeRepoUrl").get()) }
    }
}

rootProject.name = "be"
