package com.gy.smartorder.config.passport

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import java.util.Date

/**
 * 로그아웃·탈퇴로 무효화된 회원 액세스 토큰은 서명·만료가 멀쩡해도 인증 정보를 채우지 않는다(→ 보호 경로 401).
 * Redis에 닿지 못하면 거부하고(fail-closed) 진입점이 503을 내도록 표시만 남긴다.
 */
class JwtAuthenticationFilterRevocationTest {

    private val jwt = JwtTokenProvider("test-jwt-secret-test-jwt-secret-test-jwt-secret", 3_600_000L, 1_209_600_000L)
    private lateinit var store: TokenRevocationStore
    private lateinit var filter: JwtAuthenticationFilter

    @BeforeEach
    fun setUp() {
        store = mock(TokenRevocationStore::class.java)
        filter = JwtAuthenticationFilter(jwt, store, io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        SecurityContextHolder.clearContext()
    }

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    private fun run(token: String): MockHttpServletRequest {
        val request = MockHttpServletRequest("GET", "/members/me").apply { addHeader("Authorization", "Bearer $token") }
        filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
        return request
    }

    @Test
    fun `무효화되지 않은 회원 토큰은 인증된다`() {
        given(store.check(anyLong(), any(Date::class.java) ?: Date(), any())).willReturn(TokenRevocationStore.Status.VALID)

        run(jwt.generateAccessToken(7L, "USER"))

        assertThat(SecurityContextHolder.getContext().authentication?.principal).isEqualTo(7L)
    }

    @Test
    fun `로그아웃·탈퇴 이전에 발급된 회원 토큰은 인증되지 않는다`() {
        given(store.check(anyLong(), any(Date::class.java) ?: Date(), any())).willReturn(TokenRevocationStore.Status.REVOKED)

        val request = run(jwt.generateAccessToken(7L, "USER"))

        assertThat(SecurityContextHolder.getContext().authentication).isNull()
        assertThat(request.getAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE))
            .isEqualTo(TokenRevocationStore.Status.REVOKED)
    }

    @Test
    fun `Redis에 닿지 못하면 인증하지 않고 거부 사유를 남긴다`() {
        given(store.check(anyLong(), any(Date::class.java) ?: Date(), any())).willReturn(TokenRevocationStore.Status.UNAVAILABLE)

        val request = run(jwt.generateAccessToken(7L, "ADMIN"))

        assertThat(SecurityContextHolder.getContext().authentication).isNull()
        assertThat(request.getAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE))
            .isEqualTo(TokenRevocationStore.Status.UNAVAILABLE)
    }

    @Test
    fun `매장 관리자 토큰은 회원 키가 아니라 매장 키로 확인한다`() {
        given(store.checkStore(anyLong(), any(Date::class.java) ?: Date())).willReturn(TokenRevocationStore.Status.VALID)

        run(jwt.generateAccessToken(7L, JwtTokenProvider.ROLE_STORE_ADMIN))

        assertThat(SecurityContextHolder.getContext().authentication?.principal).isEqualTo(7L)
        verify(store).checkStore(eq(7L), any(Date::class.java) ?: Date())
        verify(store, never()).check(anyLong(), any(Date::class.java) ?: Date(), any())
    }

    @Test
    fun `매장 로그아웃·비밀번호 변경 이전에 발급된 매장 토큰은 인증되지 않는다`() {
        given(store.checkStore(anyLong(), any(Date::class.java) ?: Date())).willReturn(TokenRevocationStore.Status.REVOKED)

        val request = run(jwt.generateAccessToken(7L, JwtTokenProvider.ROLE_STORE_ADMIN))

        assertThat(SecurityContextHolder.getContext().authentication).isNull()
        assertThat(request.getAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE))
            .isEqualTo(TokenRevocationStore.Status.REVOKED)
    }

    @Test
    fun `세션 ID가 있는 회원 토큰은 세션까지 함께 확인한다`() {
        given(store.check(anyLong(), any(Date::class.java) ?: Date(), any())).willReturn(TokenRevocationStore.Status.VALID)

        run(jwt.generateAccessToken(7L, "USER", "session-1"))

        verify(store).check(eq(7L), any(Date::class.java) ?: Date(), eq("session-1"))
    }

    @Test
    fun `리프레시 토큰을 Authorization에 넣으면 무효화 조회 없이 인증하지 않는다`() {
        run(jwt.generateRefreshToken(7L))

        assertThat(SecurityContextHolder.getContext().authentication).isNull()
        verifyNoInteractions(store)
    }
}
