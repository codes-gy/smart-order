package com.gy.smartorder.config.passport

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Authorization: Bearer 헤더의 액세스 토큰을 검증해 SecurityContext에 인증 정보를 채워 넣는다.
 * 토큰이 없거나 유효하지 않으면 인증 없이 통과시키고, 이후 `authorizeHttpRequests` 규칙이
 * permitAll이 아닌 경로에 대해 401/403으로 처리하도록 맡긴다.
 *
 * 회원 토큰은 로그아웃·탈퇴 시각 이전에 발급됐거나 기기 세션이 끊겼으면, 매장 토큰은 매장 로그아웃·비밀번호 변경
 * 시각 이전에 발급됐으면 인증하지 않는다(TokenRevocationStore, 요청당 Redis 왕복 1회 — docs/adr/0009~0011).
 * Redis에 닿지 못해도 인증하지 않는다(fail-closed, docs/adr/0009). 거부 사유는 요청 속성에 남겨
 * JwtAuthenticationEntryPoint가 401 TOKEN_REVOKED / 503 AUTH_STATE_UNAVAILABLE로 구분해 응답한다.
 */
@Component
class JwtAuthenticationFilter(
    private val jwtTokenProvider: JwtTokenProvider,
    private val tokenRevocationStore: TokenRevocationStore,
    meterRegistry: MeterRegistry,
) : OncePerRequestFilter() {

    // 무효화로 거부한 토큰 수: revoked(로그아웃·탈퇴·세션 끊김) / unavailable(Redis 장애, fail-closed). 장애 알림에 쓴다.
    private val rejectionCounters = mapOf(
        TokenRevocationStore.Status.REVOKED to "revoked",
        TokenRevocationStore.Status.UNAVAILABLE to "unavailable",
    ).mapValues { (_, reason) ->
        Counter.builder("smartorder.auth.token.rejections").tag("reason", reason)
            .description("무효화 확인으로 거부한 토큰 수").register(meterRegistry)
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val token = resolveToken(request)

        if (token != null &&
            jwtTokenProvider.validateToken(token) &&
            jwtTokenProvider.getTokenType(token) == JwtTokenProvider.TOKEN_TYPE_ACCESS
        ) {
            val subjectId = jwtTokenProvider.getSubjectId(token)
            val role = jwtTokenProvider.getRole(token) ?: "USER"
            // STORE_ADMIN 토큰의 subject는 storeId라 매장 키로, 회원 토큰은 회원 키(+기기 세션)로 확인한다.
            val issuedAt = jwtTokenProvider.getIssuedAt(token)
            val revocation = if (role == JwtTokenProvider.ROLE_STORE_ADMIN) {
                tokenRevocationStore.checkStore(subjectId, issuedAt)
            } else {
                tokenRevocationStore.check(subjectId, issuedAt, jwtTokenProvider.getSessionId(token))
            }
            if (revocation == TokenRevocationStore.Status.REVOKED || revocation == TokenRevocationStore.Status.UNAVAILABLE) {
                request.setAttribute(REJECTION_ATTRIBUTE, revocation)
                rejectionCounters[revocation]?.increment()
            } else {
                val authorities = listOf(SimpleGrantedAuthority("ROLE_$role"))
                val authentication = UsernamePasswordAuthenticationToken(subjectId, null, authorities)
                SecurityContextHolder.getContext().authentication = authentication
            }
        }

        filterChain.doFilter(request, response)
    }

    private fun resolveToken(request: HttpServletRequest): String? {
        val bearerToken = request.getHeader("Authorization") ?: return null
        return if (bearerToken.startsWith(BEARER_PREFIX)) bearerToken.substring(BEARER_PREFIX.length) else null
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "
        val REJECTION_ATTRIBUTE: String = JwtAuthenticationFilter::class.java.name + ".REJECTION"
    }
}
