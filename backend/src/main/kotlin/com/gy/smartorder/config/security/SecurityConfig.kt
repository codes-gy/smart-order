package com.gy.smartorder.config.security

import com.gy.smartorder.config.passport.JwtAccessDeniedHandler
import com.gy.smartorder.config.passport.JwtAuthenticationEntryPoint
import com.gy.smartorder.config.passport.JwtAuthenticationFilter
import com.gy.smartorder.config.observability.MetricsTokenAuthorizationManager
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * JWT 기반 인증 설정. 세션을 쓰지 않고(STATELESS) `JwtAuthenticationFilter`가
 * `UsernamePasswordAuthenticationFilter` 앞에서 Authorization 헤더의 액세스 토큰을 검증한다.
 */
@Configuration
class SecurityConfig(
    private val jwtAuthenticationFilter: JwtAuthenticationFilter,
    private val jwtAuthenticationEntryPoint: JwtAuthenticationEntryPoint,
    private val jwtAccessDeniedHandler: JwtAccessDeniedHandler,
    private val metricsTokenAuthorizationManager: MetricsTokenAuthorizationManager,
    @Value("\${cors.allowed-origins}") private val corsAllowedOrigins: String,

) {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            cors {}
            csrf { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            httpBasic { disable() }
            formLogin { disable() }
            headers { frameOptions { sameOrigin = true } }
            exceptionHandling {
                authenticationEntryPoint = jwtAuthenticationEntryPoint
                accessDeniedHandler = jwtAccessDeniedHandler

            }
            authorizeHttpRequests {
                // /auth/** 공개 규칙보다 먼저 둔다(먼저 맞는 규칙이 이긴다).
                authorize(HttpMethod.POST, "/auth/logout-all", hasAnyRole("USER", "ADMIN"))
                authorize(HttpMethod.POST, "/auth/store-logout", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PATCH, "/auth/store-password", hasRole("STORE_ADMIN"))
                authorize("/auth/**", permitAll)
                authorize("/swagger-ui/**", permitAll)
                authorize("/swagger-ui.html", permitAll)
                authorize("/docs/**", permitAll)
                authorize("/h2-console/**", permitAll)
                // 헬스 체크만 공개. 나머지 actuator 경로는 노출도 하지 않고, 아래 anyRequest 규칙으로 인증도 요구한다.
                authorize("/actuator/health", permitAll)
                // Prometheus 지표는 METRICS_TOKEN을 가진 스크레이퍼만(회원·매장 JWT와 무관).
                authorize("/actuator/prometheus", metricsTokenAuthorizationManager)

                authorize("/admin/**", hasRole("ADMIN"))

                // 매장 목록/상세 조회(PRD B)는 로그인 전 고객도 매장을 둘러볼 수 있어야 해서 공개.
                authorize(HttpMethod.GET, "/stores/**", permitAll)
                // 메뉴 조회도 매장 상세 화면(로그인 전)에서 쓰므로 공개. 변경(POST/PUT/PATCH/DELETE)은 아래에서 STORE_ADMIN만.
                authorize(HttpMethod.GET, "/menus/**", permitAll)

                // 매장 생성은 STORE_ADMIN 계정(storeCode/비밀번호)까지 함께 발급하므로 플랫폼 관리자(ADMIN)만 허용.
                // 규칙이 없으면 anyRequest authenticated에 걸려 SMS 게스트 회원도 매장·관리자 계정을 만들 수 있었다.
                authorize(HttpMethod.POST, "/stores", hasRole("ADMIN"))

                // 매장 정보 변경은 해당 매장 로그인(POST /auth/store-login)으로 발급된 STORE_ADMIN 토큰만 허용.
                authorize(HttpMethod.PATCH, "/stores/**", hasRole("STORE_ADMIN"))

                // 카테고리/메뉴/메뉴 옵션 변경도 매장 정보 변경과 동일하게 STORE_ADMIN 토큰만 허용.
                // 조회(GET)는 로그인한 회원이면 그대로 볼 수 있도록 손대지 않음(기존 동작 유지).
                authorize(HttpMethod.POST, "/stores/*/categories", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PATCH, "/categories/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.DELETE, "/categories/**", hasRole("STORE_ADMIN"))

                authorize(HttpMethod.POST, "/menus", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PUT, "/menus/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PATCH, "/menus/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.DELETE, "/menus/**", hasRole("STORE_ADMIN"))

                authorize(HttpMethod.POST, "/menus/*/option-groups", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PATCH, "/option-groups/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.DELETE, "/option-groups/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.POST, "/option-groups/*/choices", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.PATCH, "/option-choices/**", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.DELETE, "/option-choices/**", hasRole("STORE_ADMIN"))

                // 주문 상태 변경/매장별 주문 큐 조회는 STORE_ADMIN만 — 어느 매장인지는 서비스단에서
                // principal(storeId)과 대조해 다른 매장 주문에는 접근 못하게 한다 (2026-09 보안 점검).
                authorize(HttpMethod.PATCH, "/orders/*/status", hasRole("STORE_ADMIN"))
                authorize(HttpMethod.GET, "/orders/store/**", hasRole("STORE_ADMIN"))
                // 매출이 담긴 정산은 그 매장만 본다(매장 대조는 컨트롤러). 맞지 않는 거래는 위의 /admin/** 규칙을 따른다.
                authorize("/settlements/**", hasRole("STORE_ADMIN"))

                // principal을 memberId로 쓰는 회원 전용 API는 회원 토큰(USER/ADMIN)만 허용.
                // STORE_ADMIN 토큰의 subject는 storeId라, 막지 않으면 같은 번호의 회원으로 동작해 버린다.
                authorize("/members/**", hasAnyRole("USER", "ADMIN"))
                authorize(HttpMethod.POST, "/orders", hasAnyRole("USER", "ADMIN"))
                authorize(HttpMethod.POST, "/orders/*/cancel", hasAnyRole("USER", "ADMIN"))
                authorize(HttpMethod.GET, "/orders/me", hasAnyRole("USER", "ADMIN"))
                authorize("/payments/**", hasAnyRole("USER", "ADMIN"))

                authorize(anyRequest, authenticated)
            }
            addFilterBefore<UsernamePasswordAuthenticationFilter>(jwtAuthenticationFilter)
        }
        return http.build()
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    @Bean
    fun authenticationManager(config: AuthenticationConfiguration): AuthenticationManager =
        config.authenticationManager

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val configuration = CorsConfiguration().apply {
            // 와일드카드(allowedOriginPatterns("*")) + allowCredentials(true) 조합은 임의의 외부
            // 사이트가 쿠키/Authorization 헤더를 포함한 크로스 오리진 요청을 보내도 브라우저가 이를
            // 허용해버려 CORS 보호가 사실상 무력화된다. cors.allowed-origins(CORS_ALLOWED_ORIGINS)로
            // 프로필별 허용 도메인을 명시적으로 관리한다 (쉼표로 구분해 여러 개 지정 가능).
            allowedOrigins = corsAllowedOrigins.split(",").map { it.trim() }.filter { it.isNotBlank() }
            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            allowedHeaders = listOf("*")
            allowCredentials = true
            maxAge = 3600L
        }
        return UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/**", configuration)
        }
    }
}
