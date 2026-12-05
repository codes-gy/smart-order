package com.gy.smartorder.config.passport

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.InsufficientAuthenticationException

class JwtAuthenticationEntryPointTest {

    private val entryPoint = JwtAuthenticationEntryPoint()

    private fun commence(rejection: TokenRevocationStore.Status?): MockHttpServletResponse {
        val request = MockHttpServletRequest()
        rejection?.let { request.setAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE, it) }
        val response = MockHttpServletResponse()
        entryPoint.commence(request, response, InsufficientAuthenticationException("no auth"))
        return response
    }

    @Test
    fun `토큰이 없으면 401 UNAUTHORIZED`() {
        val response = commence(null)
        assertThat(response.status).isEqualTo(401)
        assertThat(response.contentAsString).contains("\"code\":\"UNAUTHORIZED\"")
    }

    @Test
    fun `무효화된 토큰이면 401 TOKEN_REVOKED`() {
        val response = commence(TokenRevocationStore.Status.REVOKED)
        assertThat(response.status).isEqualTo(401)
        assertThat(response.contentAsString).contains("\"code\":\"TOKEN_REVOKED\"")
    }

    @Test
    fun `무효화 상태를 확인하지 못하면 503 AUTH_STATE_UNAVAILABLE`() {
        val response = commence(TokenRevocationStore.Status.UNAVAILABLE)
        assertThat(response.status).isEqualTo(503)
        assertThat(response.getContentAsString(Charsets.UTF_8)).contains("\"code\":\"AUTH_STATE_UNAVAILABLE\"")
    }
}
