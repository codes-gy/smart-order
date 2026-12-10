package com.gy.smartorder.config.observability

import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.authorization.AuthorizationResult
import org.springframework.security.core.Authentication
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.util.function.Supplier

/**
 * `/actuator/prometheus`는 공개하지 않는다. `Authorization: Bearer <METRICS_TOKEN>`을 보낸 스크레이퍼만 허용한다.
 * 토큰이 설정되지 않았으면 아무도 못 읽는다(기본 닫힘). 비교는 상수 시간(docs/adr/0014).
 */
@Component
class MetricsTokenAuthorizationManager(
    @Value("\${observability.metrics-token:}") metricsToken: String,
) : AuthorizationManager<RequestAuthorizationContext> {

    private val expected: ByteArray? = metricsToken.trim().takeIf { it.isNotEmpty() }?.let { "Bearer $it".toByteArray() }

    override fun authorize(
        authentication: Supplier<out Authentication?>,
        context: RequestAuthorizationContext,
    ): AuthorizationResult {
        val expectedHeader = expected ?: return AuthorizationDecision(false)
        val actual = context.request.getHeader("Authorization")?.toByteArray() ?: return AuthorizationDecision(false)
        return AuthorizationDecision(MessageDigest.isEqual(expectedHeader, actual))
    }
}
