// 공통 라이브러리 BE 모듈을 하나의 버전으로 묶는 BOM — docs/14. 빌더 구조.md §5-2-2
// 업무 프로젝트는 이 platform 의 버전 하나만 적는다
plugins {
    `java-platform`
}

javaPlatform { allowDependencies() }

dependencies {
    api(platform(libs.spring.boot.bom))
    // Jackson 판을 모든 모듈에서 하나로 (gradle/libs.versions.toml)
    api(platform(libs.jackson3.bom))
    api(platform(libs.jackson2.bom))
    constraints {
        rootProject.subprojects
            .filter { it.path.startsWith(":libs:be:") && it.path != project.path }
            .forEach { api(project(it.path)) }
        rootProject.findProject(":cli")?.let { api(project(it.path)) }
    }
}
