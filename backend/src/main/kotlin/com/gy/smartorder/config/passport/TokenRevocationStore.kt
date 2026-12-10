package com.gy.smartorder.config.passport

import com.gy.smartorder.common.exception.ServiceUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Date

/**
 * 토큰 무효화 저장소 — docs/adr/0009(회원 전체 로그아웃), 0010(기기별 세션), 0011(매장 토큰).
 *
 * Redis 키
 * - `auth:logout:{memberId}` = 무효화 시각(epoch ms). 이 회원의 그 이전 발급 토큰을 모두 거부(전체 로그아웃·탈퇴).
 * - `auth:session:{jti}` = memberId. 기기 세션(리프레시 토큰 jti)이 살아 있다는 표시. 지우면 그 기기의
 *   리프레시 토큰과, 그 세션으로 발급된 액세스 토큰(`sid` 클레임)이 함께 거부된다.
 * - `auth:store-logout:{storeId}` = 무효화 시각. 그 매장의 이전 발급 매장(STORE_ADMIN) 토큰을 모두 거부.
 *
 * 회원 키와 매장 키를 나눈 이유: 회원 토큰 subject는 memberId, 매장 토큰 subject는 storeId라 같은 숫자 공간을 쓴다.
 * 요청당 Redis 왕복은 1번이다(세션까지 볼 때는 MGET 한 번).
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
        const val SESSION_KEY_PREFIX = "auth:session:"
        const val STORE_KEY_PREFIX = "auth:store-logout:"
    }

    /** 지금 이전에 발급된 이 회원의 액세스·리프레시 토큰을 모두 무효화한다. Redis에 쓰지 못하면 503으로 알린다(로그아웃·탈퇴 실패). */
    fun revokeAllIssuedBefore(memberId: Long, at: Long = System.currentTimeMillis()) {
        val ttlMillis = maxOf(jwtTokenProvider.accessTokenTtlMillis(), jwtTokenProvider.refreshTokenTtlMillis())
        write("저장") { redisTemplate.opsForValue().set(KEY_PREFIX + memberId, at.toString(), Duration.ofMillis(ttlMillis)) }
    }

    /** 지금 이전에 발급된 이 매장의 매장 토큰을 모두 무효화한다. 매장 토큰은 액세스 토큰뿐이라 그 수명만큼 보관한다. */
    fun revokeStoreTokensIssuedBefore(storeId: Long, at: Long = System.currentTimeMillis()) {
        write("저장") {
            redisTemplate.opsForValue().set(STORE_KEY_PREFIX + storeId, at.toString(), Duration.ofMillis(jwtTokenProvider.accessTokenTtlMillis()))
        }
    }

    /** 로그인 때 새 기기 세션(리프레시 토큰 jti)을 등록한다. 리프레시 토큰 수명만큼 보관. 실패하면 503 — 등록 안 된 토큰은 어차피 거부된다. */
    fun registerSession(memberId: Long, sessionId: String) {
        write("저장") {
            redisTemplate.opsForValue().set(
                SESSION_KEY_PREFIX + sessionId,
                memberId.toString(),
                Duration.ofMillis(jwtTokenProvider.refreshTokenTtlMillis()),
            )
        }
    }

    /** 기기 세션 하나를 끊는다(기기별 로그아웃). */
    fun revokeSession(sessionId: String) {
        write("삭제") { redisTemplate.delete(SESSION_KEY_PREFIX + sessionId) }
    }

    /**
     * 회원 토큰 확인. JWT iat는 초 단위라, 무효화와 같은 초에 발급된 토큰도 거부된다(iat <= 무효화 시각).
     * [sessionId]가 있으면(4차 이후 발급 토큰) 그 세션이 등록돼 있고 이 회원 것인지도 본다 — 같은 왕복(MGET)으로.
     * Redis에 닿지 못하면 UNAVAILABLE — 호출하는 쪽이 거부(fail-closed)한다.
     */
    fun check(memberId: Long, issuedAt: Date, sessionId: String? = null): Status {
        if (sessionId == null) return checkTimestamp(KEY_PREFIX + memberId, issuedAt)
        val values = try {
            redisTemplate.opsForValue().multiGet(listOf(KEY_PREFIX + memberId, SESSION_KEY_PREFIX + sessionId))
        } catch (ex: DataAccessException) {
            return unavailable(ex)
        } ?: return Status.UNAVAILABLE
        if (isRevokedAt(values.getOrNull(0), issuedAt)) return Status.REVOKED
        return if (values.getOrNull(1) == memberId.toString()) Status.VALID else Status.REVOKED
    }

    /** 매장 토큰 확인(로그아웃·비밀번호 변경 시각 이전 발급이면 거부). */
    fun checkStore(storeId: Long, issuedAt: Date): Status = checkTimestamp(STORE_KEY_PREFIX + storeId, issuedAt)

    private fun checkTimestamp(key: String, issuedAt: Date): Status {
        val value = try {
            redisTemplate.opsForValue().get(key)
        } catch (ex: DataAccessException) {
            return unavailable(ex)
        }
        return if (isRevokedAt(value, issuedAt)) Status.REVOKED else Status.VALID
    }

    private fun isRevokedAt(revokedAtValue: String?, issuedAt: Date): Boolean {
        val revokedAt = revokedAtValue?.toLongOrNull() ?: return false
        return issuedAt.time <= revokedAt
    }

    private fun unavailable(ex: DataAccessException): Status {
        log.warn("토큰 무효화 상태를 Redis에서 읽지 못해 요청을 거부합니다: {}", ex.message)
        return Status.UNAVAILABLE
    }

    private fun write(action: String, block: () -> Unit) {
        try {
            block()
        } catch (ex: DataAccessException) {
            throw ServiceUnavailableException("AUTH_STATE_UNAVAILABLE", "인증 상태를 ${action}할 수 없어요. 잠시 후 다시 시도해 주세요.")
        }
    }
}
