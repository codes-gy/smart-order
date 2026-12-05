package com.gy.smartorder.config.passport

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.stereotype.Component

/**
 * 인증 없이 보호된 엔드포인트에 접근했을 때 `ErrorResponse`(`{ code, message }`) 규격으로 401을 내려준다.
 * JwtAuthenticationFilter가 무효화된 토큰이라고 표시했으면 401 TOKEN_REVOKED,
 * 무효화 상태를 확인하지 못했으면(Redis 장애) 503 AUTH_STATE_UNAVAILABLE — 클라이언트가 토큰을 버리지 않고 재시도하게 한다.
 */
@Component
class JwtAuthenticationEntryPoint : AuthenticationEntryPoint {

    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: AuthenticationException,
    ) {
        val (status, body) = when (request.getAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE)) {
            TokenRevocationStore.Status.REVOKED -> HttpServletResponse.SC_UNAUTHORIZED to
                """{"code":"TOKEN_REVOKED","message":"로그아웃되었거나 탈퇴한 계정의 토큰입니다. 다시 로그인해 주세요."}"""
            TokenRevocationStore.Status.UNAVAILABLE -> HttpServletResponse.SC_SERVICE_UNAVAILABLE to
                """{"code":"AUTH_STATE_UNAVAILABLE","message":"인증 상태를 확인할 수 없어요. 잠시 후 다시 시도해 주세요."}"""
            else -> HttpServletResponse.SC_UNAUTHORIZED to
                """{"code":"UNAUTHORIZED","message":"인증이 필요합니다."}"""
        }
        response.status = status
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = "UTF-8"
        response.writer.write(body)
    }
}
