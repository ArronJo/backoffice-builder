package com.snc.backoffice

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/** 업무 서버 — 빌더가 한 번만 만든다. 정책은 공통 라이브러리(backoffice-starter)가 의존성만으로 건다 */
@SpringBootApplication
class Application

fun main(args: Array<String>) {
    runApplication<Application>(*args)
}
