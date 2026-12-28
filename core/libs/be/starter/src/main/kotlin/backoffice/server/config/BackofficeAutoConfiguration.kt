package backoffice.server.config

import backoffice.pii.PiiJson
import backoffice.server.access.IpBlockGuard
import backoffice.server.access.IpBlockList
import backoffice.server.account.Accounts
import backoffice.server.attachment.Attachments
import backoffice.server.audit.Aggregates
import backoffice.server.audit.AuditWriter
import backoffice.server.auth.Sessions
import backoffice.server.db.SqliteErrors
import backoffice.server.notice.Blocks
import backoffice.server.pii.AccessRequests
import backoffice.server.web.ApiCatalog
import backoffice.server.web.ApiFilter
import backoffice.server.web.AuthInterceptor
import backoffice.server.web.ClientIp
import backoffice.server.web.IpGateFilter
import backoffice.server.web.Preparations
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import javax.sql.DataSource

/**
 * 공통 라이브러리 — 업무 프로젝트가 의존성만 넣으면 정책이 걸린다 (docs/14. 빌더 구조.md §4 — "지나가면 걸리는" 방식).
 * 업무 코드는 아무것도 부르지 않는다.
 */
@AutoConfiguration(before = [DataSourceAutoConfiguration::class])
@EnableConfigurationProperties(BackofficeProperties::class)
@EnableScheduling
@ComponentScan("backoffice.server")
@Import(DataSourceConfig::class, KeysConfig::class)
class BackofficeAutoConfiguration {
    /** 응답 JSON 의 `@Pii` 칸을 가린다 (docs/14. 빌더 구조.md §4-3) */
    @Bean
    fun piiJsonCustomizer() = JsonMapperBuilderCustomizer { it.addModule(PiiJson.module(PiiJson.Mode.RESPONSE)) }

    @Bean
    fun jdbcClient(dataSource: DataSource): JdbcClient = JdbcClient.create(JdbcTemplate(dataSource).apply { exceptionTranslator = SqliteErrors() })

    @Bean
    fun apiCatalog(mapping: RequestMappingHandlerMapping) = ApiCatalog(mapping)

    @Bean
    fun startupChecks(
        props: BackofficeProperties,
        catalog: ApiCatalog,
        beanFactory: BeanFactory,
    ) = StartupChecks(props, catalog, beanFactory)

    @Suppress("LongParameterList")
    @Bean
    fun apiFilter(
        clientIp: ClientIp,
        sessions: Sessions,
        aggregates: Aggregates,
        writer: AuditWriter,
        catalog: ApiCatalog,
        props: BackofficeProperties,
        deviceInfo: backoffice.server.account.DeviceInfo,
        txm: PlatformTransactionManager,
        guard: IpBlockGuard,
        blocks: Blocks,
        service: backoffice.server.service.ServiceAuth,
        accounts: backoffice.server.account.Accounts,
        auth: ObjectProvider<AuthInterceptor>,
        attachments: ObjectProvider<Attachments>,
        preparations: Preparations,
    ): FilterRegistrationBean<ApiFilter> {
        val r =
            FilterRegistrationBean(
                ApiFilter(clientIp, sessions, aggregates, writer, catalog, props, deviceInfo, txm, guard, blocks, service, accounts, auth, attachments, preparations),
            )
        r.addUrlPatterns("/api/*")
        r.order = Ordered.HIGHEST_PRECEDENCE + FILTER_ORDER
        return r
    }

    /** 화면 IP 확인 — Next proxy 가 부른다 (docs/01. 접근 통제.md §1-8) */
    @Bean
    fun ipGateFilter(
        clientIp: ClientIp,
        aggregates: Aggregates,
        blocks: IpBlockList,
    ): FilterRegistrationBean<IpGateFilter> {
        val r = FilterRegistrationBean(IpGateFilter(clientIp, aggregates, blocks))
        r.addUrlPatterns(IpGateFilter.PATH)
        r.order = Ordered.HIGHEST_PRECEDENCE + FILTER_ORDER
        return r
    }

    /** 처리기 앞 권한 판정 — 인터셉터와 ApiFilter(업로드 검사 전 미리 보기)가 같은 것을 쓴다 */
    @Bean
    fun authInterceptor(
        blocks: Blocks,
        accounts: Accounts,
        access: AccessRequests,
        jdbc: JdbcClient,
        policy: backoffice.server.account.AccountPolicy,
    ) = AuthInterceptor(accounts, access, jdbc, blocks, policy)

    @Bean
    fun backofficeWebMvc(auth: AuthInterceptor) =
        object : WebMvcConfigurer {
            override fun addInterceptors(registry: InterceptorRegistry) {
                registry.addInterceptor(auth).addPathPatterns("/api/**")
            }
        }

    companion object {
        private const val FILTER_ORDER = 10
    }
}
