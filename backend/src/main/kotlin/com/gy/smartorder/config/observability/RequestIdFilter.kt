package com.gy.smartorder.config.observability

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

/**
 * 요청마다 ID를 MDC(`requestId`)에 넣어, 그 요청 동안 남는 모든 로그(구조화 로그 JSON 포함)에 함께 찍히게 한다.
 * 프록시·클라이언트가 보낸 `X-Request-Id`가 안전한 형식이면 이어 쓰고, 없거나 이상하면(로그 주입 방지) 새로 만든다.
 * 응답 헤더로도 돌려줘 사용자 문의를 로그와 맞춰 볼 수 있다. 보안 필터보다 먼저 돈다(docs/adr/0014).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter : OncePerRequestFilter() {

    companion object {
        const val HEADER = "X-Request-Id"
        const val MDC_KEY = "requestId"
        private val SAFE_ID = Regex("^[A-Za-z0-9._-]{1,64}$")
    }

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        val requestId = request.getHeader(HEADER)?.takeIf { SAFE_ID.matches(it) } ?: UUID.randomUUID().toString()
        MDC.put(MDC_KEY, requestId)
        response.setHeader(HEADER, requestId)
        try {
            filterChain.doFilter(request, response)
        } finally {
            MDC.remove(MDC_KEY)
        }
    }
}
