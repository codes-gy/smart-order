package com.gy.smartorder.config.passport

import com.gy.smartorder.common.exception.ServiceUnavailableException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.Date

class TokenRevocationStoreTest {

    private lateinit var redisTemplate: StringRedisTemplate
    private lateinit var ops: ValueOperations<String, String>
    private lateinit var store: TokenRevocationStore

    @BeforeEach
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        redisTemplate = mock(StringRedisTemplate::class.java)
        ops = mock(ValueOperations::class.java) as ValueOperations<String, String>
        given(redisTemplate.opsForValue()).willReturn(ops)
        store = TokenRevocationStore(redisTemplate, JwtTokenProvider("test-jwt-secret-test-jwt-secret-test-jwt-secret", 3_600_000L, 1_209_600_000L))
    }

    @Test
    fun `무효화 시각은 액세스·리프레시 토큰 최대 수명 중 긴 쪽만큼 보관한다`() {
        store.revokeAllIssuedBefore(3L, at = 5_000L)

        verify(ops).set("auth:logout:3", "5000", Duration.ofMillis(1_209_600_000L))
    }

    @Test
    fun `무효화 시각 이전·같은 시각에 발급된 토큰은 REVOKED, 이후는 VALID`() {
        given(ops.get("auth:logout:3")).willReturn("5000")

        assertThat(store.check(3L, Date(4_000L))).isEqualTo(TokenRevocationStore.Status.REVOKED)
        assertThat(store.check(3L, Date(5_000L))).isEqualTo(TokenRevocationStore.Status.REVOKED)
        assertThat(store.check(3L, Date(6_000L))).isEqualTo(TokenRevocationStore.Status.VALID)
    }

    @Test
    fun `기록이 없으면 VALID`() {
        assertThat(store.check(3L, Date(4_000L))).isEqualTo(TokenRevocationStore.Status.VALID)
    }

    @Test
    fun `Redis에 닿지 못하면 UNAVAILABLE`() {
        given(ops.get("auth:logout:3")).willThrow(RedisConnectionFailureException("down"))

        assertThat(store.check(3L, Date(4_000L))).isEqualTo(TokenRevocationStore.Status.UNAVAILABLE)
    }

    @Test
    fun `무효화 시각을 Redis에 쓰지 못하면 503 예외로 알린다`() {
        willThrow(RedisConnectionFailureException("down"))
            .given(ops).set("auth:logout:3", "5000", Duration.ofMillis(1_209_600_000L))

        assertThatThrownBy { store.revokeAllIssuedBefore(3L, at = 5_000L) }
            .isInstanceOf(ServiceUnavailableException::class.java)
    }

    @Test
    fun `세션 ID가 있으면 무효화 시각과 세션을 MGET 한 번으로 보고, 세션이 없거나 다른 회원 것이면 REVOKED`() {
        given(ops.multiGet(listOf("auth:logout:3", "auth:session:s1"))).willReturn(listOf(null, "3"))
        given(ops.multiGet(listOf("auth:logout:3", "auth:session:gone"))).willReturn(listOf(null, null))
        given(ops.multiGet(listOf("auth:logout:3", "auth:session:other"))).willReturn(listOf(null, "4"))

        assertThat(store.check(3L, Date(4_000L), "s1")).isEqualTo(TokenRevocationStore.Status.VALID)
        assertThat(store.check(3L, Date(4_000L), "gone")).isEqualTo(TokenRevocationStore.Status.REVOKED)
        assertThat(store.check(3L, Date(4_000L), "other")).isEqualTo(TokenRevocationStore.Status.REVOKED)
    }

    @Test
    fun `세션이 살아 있어도 전체 로그아웃 시각 이전 발급이면 REVOKED`() {
        given(ops.multiGet(listOf("auth:logout:3", "auth:session:s1"))).willReturn(listOf("5000", "3"))

        assertThat(store.check(3L, Date(4_000L), "s1")).isEqualTo(TokenRevocationStore.Status.REVOKED)
    }

    @Test
    fun `세션 등록은 리프레시 토큰 수명만큼, 매장 무효화는 액세스 토큰 수명만큼 보관한다`() {
        store.registerSession(3L, "s1")
        store.revokeStoreTokensIssuedBefore(9L, at = 7_000L)

        verify(ops).set("auth:session:s1", "3", Duration.ofMillis(1_209_600_000L))
        verify(ops).set("auth:store-logout:9", "7000", Duration.ofMillis(3_600_000L))
    }

    @Test
    fun `매장 토큰은 매장 키로 확인한다`() {
        given(ops.get("auth:store-logout:9")).willReturn("7000")

        assertThat(store.checkStore(9L, Date(7_000L))).isEqualTo(TokenRevocationStore.Status.REVOKED)
        assertThat(store.checkStore(9L, Date(8_000L))).isEqualTo(TokenRevocationStore.Status.VALID)
        assertThat(store.check(9L, Date(1_000L))).isEqualTo(TokenRevocationStore.Status.VALID)
    }
}
