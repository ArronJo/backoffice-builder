package backoffice.server.config

import backoffice.logging.ArgumentRenderer
import backoffice.logging.LogMaskingSelfTest
import backoffice.server.web.ApiCatalog
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.AutoConfigurationPackages

/**
 * 기동 검사 — 하나라도 실패하면 기동을 막는다.
 * - 로그 마스킹 자체 점검 (docs/07. 개인정보 처리.md §2-7)
 * - 서버 로그 보관 1년 이상 (§2-9)
 * - API 규칙 — 모든 `/api/` 처리기가 공통 라이브러리를 지나는가 (docs/02. API 규칙.md §1-4 · §3)
 * - 인증 예외 — 고정 목록과 정확히 같은가. 기동 로그에 목록을 찍는다 (docs/02. API 규칙.md §6-6)
 */
class StartupChecks(
    private val props: BackofficeProperties,
    private val catalog: ApiCatalog,
    private val beanFactory: BeanFactory,
) : SmartInitializingSingleton {
    private val log = LoggerFactory.getLogger(StartupChecks::class.java)

    override fun afterSingletonsInstantiated() {
        // 업무 프로젝트의 DTO 도 로그 바인딩 값에서 칸마다 가린다
        if (AutoConfigurationPackages.has(beanFactory)) {
            ArgumentRenderer.ownPackages = ArgumentRenderer.ownPackages + AutoConfigurationPackages.get(beanFactory).map { "$it." }
        }
        check(props.log.retentionDays >= MIN_LOG_DAYS) { "서버 로그 보관 기간은 1년(365일) 아래로 내릴 수 없다: ${props.log.retentionDays}" }
        log.info("서버 로그 보관: {}일 ({})", props.log.retentionDays, props.log.dir)
        // 서버 로그에는 최초 등록 · 초기화 임시번호가 남는다 — 폴더 700 · 파일 600 으로 다른 OS 계정이 읽지 못하게
        OwnerOnly.restrict(
            java.nio.file.Path
                .of(props.log.dir)
                .toAbsolutePath(),
        )
        if (!props.session.secureCookie) {
            log.warn(
                "!!! 세션 쿠키 Secure 꺼짐 — 쿠키 이름 sid, HTTPS 가 아니어도 보낸다. 이 PC(127.0.0.1)에서만 접속하는 구성 전용이다. " +
                    "다른 PC 에서 접속하는 서버는 HTTPS 를 두고 backoffice.session.secure-cookie 를 지운다 (docs/03. 로그인.md §6-11-1)",
            )
        }
        val n = LogMaskingSelfTest.verify()
        log.info("로그 마스킹 자체 점검: 통과 (appender {}개)", n)
        catalog.verify()
        log.info("인증 예외 API: {}개 {}", ApiCatalog.PUBLIC_APIS.size, ApiCatalog.PUBLIC_APIS)
        if (props.access.allow.isEmpty()) log.warn("설정 파일의 IP 허용 목록이 비어 있다 — 화면에서 더한 항목 밖의 모든 API 요청을 거절한다 (backoffice.access.allow)")
    }

    companion object {
        private const val MIN_LOG_DAYS = 365
    }
}
