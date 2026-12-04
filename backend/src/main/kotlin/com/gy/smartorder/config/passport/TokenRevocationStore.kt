package com.gy.smartorder.config.passport

import com.gy.smartorder.common.exception.ServiceUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Date

/**
 * 회원 토큰 무효화(블랙리스트) 저장소 — docs/adr/0009 참고.
 *
 * 토큰 문자열을 저장하지 않고 "이 회원은 이 시각 이전에 발급된 토큰을 모두 무효"라는 시각 하나만
 * `auth:logout:{memberId}`에 둔다. 로그아웃·탈퇴 때 기록하고, 액세스 토큰(JwtAuthenticationFilter)과
 * 리프레시 토큰(AuthService.refresh) 둘 다 같은 기준으로 거부한다.
 * TTL은 액세스·리프레시 토큰 최대 수명 중 긴 쪽 — 그 뒤엔 그 이전에 발급된 토큰이 전부 만료돼 키가 필요 없다.
 *
 * subject가 memberId인 회원 토큰에만 쓴다. STORE_ADMIN 토큰의 subject는 storeId라 같은 숫자 공간을 공유하므로
 * 이 키로 확인하면 무관한 회원의 로그아웃에 매장 토큰이 끊기는 사고가 난다.
 */
@Component
class TokenRevocationStore(
    private val redisTemplate: StringRedisTemplate,
    private val jwtTokenProvider: JwtTokenProvider,
) {
    enum class Status { VALID, REVOKED, UNAVAILABLE }

    companion object {
        private val log = LoggerFactory.getLogger(TokenRevocationStore::class.java)
        const val KEY_PREFIX = "auth:logout:"
    }

    /** 지금 이전에 발급된 이 회원의 액세스·리프레시 토큰을 모두 무효화한다. Redis에 쓰지 못하면 503으로 알린다(로그아웃·탈퇴 실패). */
    fun revokeAllIssuedBefore(memberId: Long, at: Long = System.currentTimeMillis()) {
        val ttlMillis = maxOf(jwtTokenProvider.accessTokenTtlMillis(), jwtTokenProvider.refreshTokenTtlMillis())
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + memberId, at.toString(), Duration.ofMillis(ttlMillis))
        } catch (ex: DataAccessException) {
            throw ServiceUnavailableException("AUTH_STATE_UNAVAILABLE", "인증 상태를 저장할 수 없어요. 잠시 후 다시 시도해 주세요.")
        }
    }

    /**
     * 요청당 Redis GET 1회. JWT iat는 초 단위라, 무효화와 같은 초에 발급된 토큰도 거부된다(iat <= 무효화 시각).
     * Redis에 닿지 못하면 UNAVAILABLE — 호출하는 쪽이 거부(fail-closed)한다.
     */
    fun check(memberId: Long, issuedAt: Date): Status {
        val revokedAt = try {
            redisTemplate.opsForValue().get(KEY_PREFIX + memberId)?.toLongOrNull()
        } catch (ex: DataAccessException) {
            log.warn("토큰 무효화 상태를 Redis에서 읽지 못해 요청을 거부합니다: {}", ex.message)
            return Status.UNAVAILABLE
        }
        return if (revokedAt != null && issuedAt.time <= revokedAt) Status.REVOKED else Status.VALID
    }
}
