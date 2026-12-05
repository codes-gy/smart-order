package com.gy.smartorder.auth

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.ServiceUnavailableException
import com.gy.smartorder.common.exception.TooManyRequestsException
import com.gy.smartorder.common.exception.UnauthorizedException
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberStatus
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.store.StoreAccountRepository
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.auth.oauth.SocialTokenVerifier
import com.gy.smartorder.coupon.CouponService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

@Service
@Transactional(readOnly = true)
class AuthService(
    private val memberRepository: MemberRepository,
    private val storeAccountRepository: StoreAccountRepository,
    private val storeRepository: StoreRepository,
    private val passwordEncoder: PasswordEncoder,
    private val jwtTokenProvider: JwtTokenProvider,
    private val redisTemplate: StringRedisTemplate,
    private val tokenRevocationStore: TokenRevocationStore,
    private val couponService: CouponService,
    socialTokenVerifiers: List<SocialTokenVerifier>,
) {

    private val socialTokenVerifiersByProvider = socialTokenVerifiers.associateBy { it.provider }

    companion object {
        private val log = LoggerFactory.getLogger(AuthService::class.java)
        private const val SMS_CODE_KEY_PREFIX = "sms:auth:"
        private val SMS_CODE_TTL: Duration = Duration.ofMinutes(3)
        private val PHONE_NUMBER_REGEX = Regex("^01[0-9]-?[0-9]{3,4}-?[0-9]{4}$")

        // SMS OTP 남용 방지. 4자리(9천 가지) 코드라 시도 횟수를 제한하지 않으면 자동화로 맞힐 수 있다.
        // 번호당 코드 1개에 최대 5번까지만 비교하고, 발송은 번호·IP별로 1시간 한도를 둔다.
        private const val SMS_ATTEMPTS_KEY_PREFIX = "sms:auth:attempts:"
        private const val SMS_SEND_PHONE_KEY_PREFIX = "sms:send:phone:"
        private const val SMS_SEND_IP_KEY_PREFIX = "sms:send:ip:"
        private const val SMS_VERIFY_IP_KEY_PREFIX = "sms:verify:ip:"
        private const val SMS_MAX_VERIFY_ATTEMPTS = 5L
        private const val SMS_MAX_SENDS_PER_PHONE = 5L
        private const val SMS_MAX_SENDS_PER_IP = 20L
        private const val SMS_MAX_VERIFIES_PER_IP = 30L
        private val SMS_RATE_WINDOW: Duration = Duration.ofHours(1)
    }

    // 로그아웃 시점을 memberId 기준으로 기록해두고, 그 시점 이전에 발급된 이 회원의 액세스·리프레시 토큰을
    // 전부 무효화한다(토큰 자체를 저장하지 않는 방식 — 토큰 문자열을 서버에 남기지 않아도 됨).
    // 프론트 authApi.logout()이 인자를 받지 않으므로(=특정 refreshToken을 지목할 수 없으므로) 이 회원의
    // 모든 토큰을 한 번에 무효화하는 방식을 택했다. 액세스 토큰은 JwtAuthenticationFilter, 리프레시 토큰은
    // refresh()가 같은 기준으로 거부한다(TokenRevocationStore, docs/adr/0009).
    @Transactional
    fun logout(memberId: Long?) {
        if (memberId == null) return
        tokenRevocationStore.revokeAllIssuedBefore(memberId)
    }

    /**
     * 기기별 로그아웃: 이 리프레시 토큰의 기기 세션(jti)만 끊는다. 그 세션으로 발급된 액세스 토큰(`sid`)도 함께 거부된다.
     * 리프레시 토큰을 가진 쪽이 곧 그 기기라서 액세스 토큰 없이도(만료됐어도) 호출할 수 있다.
     * 서명이 틀렸거나 이미 만료된 토큰은 끊을 세션이 없으므로 아무것도 하지 않는다.
     * jti가 없는 4차 이전 토큰은 기기를 가려낼 수 없어 그 회원 전체를 로그아웃한다.
     */
    fun logoutDevice(refreshToken: String) {
        if (!jwtTokenProvider.validateToken(refreshToken) ||
            jwtTokenProvider.getTokenType(refreshToken) != JwtTokenProvider.TOKEN_TYPE_REFRESH
        ) {
            return
        }
        val sessionId = jwtTokenProvider.getJti(refreshToken)
        if (sessionId == null) {
            tokenRevocationStore.revokeAllIssuedBefore(jwtTokenProvider.getSubjectId(refreshToken))
        } else {
            tokenRevocationStore.revokeSession(sessionId)
        }
    }

    /** 매장 관리자 로그아웃: 지금까지 발급된 이 매장의 매장 토큰을 모두 끊는다(매장 토큰은 기기 구분이 없다, docs/adr/0011). */
    fun storeLogout(storeId: Long) {
        tokenRevocationStore.revokeStoreTokensIssuedBefore(storeId)
    }

    /**
     * 매장 비밀번호 변경. 현재 비밀번호가 맞아야 하고, 바꾼 뒤 기존 매장 토큰을 모두 끊는다(유출된 비밀번호로 받은 토큰 차단).
     * Redis 기록이 실패하면 예외로 트랜잭션이 롤백돼 비밀번호도 바뀌지 않는다.
     */
    @Transactional
    fun changeStorePassword(storeId: Long, request: AuthDto.StorePasswordChangeRequest) {
        val storeAccount = storeAccountRepository.findByStoreId(storeId)
            ?: throw UnauthorizedException("INVALID_CREDENTIALS", "매장 계정을 찾을 수 없습니다.")
        if (!passwordEncoder.matches(request.currentPassword, storeAccount.password)) {
            throw UnauthorizedException("INVALID_CREDENTIALS", "현재 비밀번호가 올바르지 않습니다.")
        }
        storeAccount.password = requireNotNull(passwordEncoder.encode(request.newPassword))
        storeAccountRepository.save(storeAccount)
        tokenRevocationStore.revokeStoreTokensIssuedBefore(storeId)
    }

    @Transactional
    fun signup(request: AuthDto.SignUpRequest): AuthDto.LoginResponse {
        if (memberRepository.findByEmail(request.email) != null) {
            throw ConflictException("EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다.")
        }

        val member = try {
            memberRepository.save(
                Member(
                    email = request.email,
                    password = passwordEncoder.encode(request.password),
                    nickname = request.nickname,
                    phoneNumber = request.phoneNumber,
                )
            )
        } catch (ex: DataIntegrityViolationException) {
            // 위 pre-check 통과 직후, 동시에 들어온 다른 요청이 먼저 같은 email/phoneNumber로 저장을
            // 마친 경쟁 상태 — Order/Payment의 idempotency 재조회와 달리 여기서는 "같은 요청의 재시도"가
            // 아니라 실제로 남이 선점한 것이므로, 기존 회원을 반환하지 않고 동일한 409로 변환해 던진다.
            if (memberRepository.findByEmail(request.email) != null) {
                throw ConflictException("EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다.")
            }
            if (request.phoneNumber != null && memberRepository.findByPhoneNumber(request.phoneNumber) != null) {
                throw ConflictException("PHONE_NUMBER_ALREADY_EXISTS", "이미 가입된 휴대폰 번호입니다.")
            }
            throw ex
        }

        val memberId = requireNotNull(member.id)
        couponService.issueWelcomeCoupon(memberId)
        return issueMemberTokens(memberId, member.role.name)
    }

    fun login(request: AuthDto.LoginRequest): AuthDto.LoginResponse {
        // 이메일/비밀번호 계정이 아닌 회원(소셜·SMS 전용)은 password가 null이라 matches()까지 갈 필요 없이 여기서 걸러진다.
        val member = memberRepository.findByEmail(request.email)
            ?.takeIf { it.password != null }
            ?: throw UnauthorizedException("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다.")

        if (!passwordEncoder.matches(request.password, member.password)) {
            throw UnauthorizedException("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다.")
        }

        if (member.status != MemberStatus.ACTIVE) {
            throw UnauthorizedException("MEMBER_NOT_ACTIVE", "이용이 제한된 계정입니다.")
        }

        val memberId = requireNotNull(member.id)
        return issueMemberTokens(memberId, member.role.name)
    }

    @Transactional
    fun socialLogin(request: AuthDto.SocialLoginRequest): AuthDto.SocialLoginResponse {
        // 카카오는 /v1/user/access_token_info, 애플은 공개 JWKS로 accessToken을 각 제공자 서버에 검증하고
        // 그 결과로 받은 사용자 식별자를 socialId로 쓴다 — 클라이언트가 보낸 값은 신뢰하지 않는다.
        val verifier = socialTokenVerifiersByProvider[request.provider]
            ?: throw BadRequestException("UNSUPPORTED_SOCIAL_PROVIDER", "지원하지 않는 소셜 로그인 제공자입니다.")
        val socialId = verifier.verify(request.accessToken)

        val existingMember = memberRepository.findBySocialProviderAndSocialId(request.provider, socialId)
        val member = existingMember
            ?: memberRepository.save(
                Member(
                    socialProvider = request.provider,
                    socialId = socialId,
                    nickname = request.nickname ?: "${request.provider} 사용자",
                )
            )

        if (member.status != MemberStatus.ACTIVE) {
            throw UnauthorizedException("MEMBER_NOT_ACTIVE", "이용이 제한된 계정입니다.")
        }

        val memberId = requireNotNull(member.id)
        issueWelcomeCouponForNewMember(existingMember, memberId)
        return AuthDto.SocialLoginResponse(
            user = AuthDto.AuthUserResponse.from(member, isGuest = false),
            tokens = issueMemberTokens(memberId, member.role.name),
        )
    }

    fun refresh(request: AuthDto.RefreshTokenRequest): AuthDto.RefreshResponse {
        val token = request.refreshToken
        if (!jwtTokenProvider.validateToken(token) ||
            jwtTokenProvider.getTokenType(token) != JwtTokenProvider.TOKEN_TYPE_REFRESH
        ) {
            throw UnauthorizedException("INVALID_REFRESH_TOKEN", "리프레시 토큰이 유효하지 않습니다.")
        }

        val member = memberRepository.findById(jwtTokenProvider.getSubjectId(token)).orElseThrow {
            UnauthorizedException("INVALID_REFRESH_TOKEN", "리프레시 토큰이 유효하지 않습니다.")
        }
        if (member.status != MemberStatus.ACTIVE) {
            throw UnauthorizedException("INVALID_REFRESH_TOKEN", "리프레시 토큰이 유효하지 않습니다.")
        }

        val memberId = requireNotNull(member.id)
        // jti가 있는 토큰(4차 이후 발급)은 그 기기 세션이 살아 있어야 한다. 없는 토큰은 전체 로그아웃 시각만 본다(docs/adr/0010).
        val sessionId = jwtTokenProvider.getJti(token)
        when (tokenRevocationStore.check(memberId, jwtTokenProvider.getIssuedAt(token), sessionId)) {
            TokenRevocationStore.Status.REVOKED ->
                throw UnauthorizedException("INVALID_REFRESH_TOKEN", "리프레시 토큰이 유효하지 않습니다.")
            // 무효화 여부를 모르면 발급하지 않는다(fail-closed). 401이 아니라 503이라 클라이언트가 토큰을 지우지 않는다.
            TokenRevocationStore.Status.UNAVAILABLE ->
                throw ServiceUnavailableException("AUTH_STATE_UNAVAILABLE", "인증 상태를 확인할 수 없어요. 잠시 후 다시 시도해 주세요.")
            TokenRevocationStore.Status.VALID -> Unit
        }
        return AuthDto.RefreshResponse(
            accessToken = jwtTokenProvider.generateAccessToken(memberId, member.role.name, sessionId),
        )
    }

    // 비회원 주문용 휴대폰 SMS OTP 로그인 플로우 (F-00). 실제 발송 벤더 연동 전까지는 콘솔 로그로만 코드를 노출하는 mock.
    fun sendSms(request: AuthDto.SendSmsRequest, clientIp: String? = null): AuthDto.SendSmsResponse {
        if (!PHONE_NUMBER_REGEX.matches(request.phoneNumber)) {
            throw BadRequestException("INVALID_PHONE", "올바른 휴대폰 번호 형식이 아닙니다.")
        }
        if (countInWindow(SMS_SEND_PHONE_KEY_PREFIX + phoneDigits(request.phoneNumber), SMS_RATE_WINDOW) > SMS_MAX_SENDS_PER_PHONE ||
            (clientIp != null && countInWindow(SMS_SEND_IP_KEY_PREFIX + clientIp, SMS_RATE_WINDOW) > SMS_MAX_SENDS_PER_IP)
        ) {
            throw TooManyRequestsException("SMS_RATE_LIMITED", "인증번호 요청이 너무 많아요. 잠시 후 다시 시도해 주세요.")
        }

        val code = (1000..9999).random().toString()
        redisTemplate.opsForValue().set(SMS_CODE_KEY_PREFIX + request.phoneNumber, code, SMS_CODE_TTL)
        // 새 코드는 새 시도 횟수로 시작한다(발송 자체가 번호·IP별로 제한되므로 무한 재시도는 불가).
        redisTemplate.delete(SMS_ATTEMPTS_KEY_PREFIX + request.phoneNumber)
        log.info("[SMS mock] phoneNumber={} code={}", request.phoneNumber, code)

        return AuthDto.SendSmsResponse(success = true)
    }

    // 인증 성공 시 phoneNumber 기준 find-or-create. 재방문 여부와 무관하게 isGuest는 항상 true로 내려준다(프론트 계약, 소셜 로그인 isGuest=false와 대비).
    @Transactional
    fun verifySms(request: AuthDto.VerifySmsRequest, clientIp: String? = null): AuthDto.SocialLoginResponse {
        if (clientIp != null && countInWindow(SMS_VERIFY_IP_KEY_PREFIX + clientIp, SMS_RATE_WINDOW) > SMS_MAX_VERIFIES_PER_IP) {
            throw TooManyRequestsException("SMS_RATE_LIMITED", "인증 시도가 너무 많아요. 잠시 후 다시 시도해 주세요.")
        }

        val key = SMS_CODE_KEY_PREFIX + request.phoneNumber
        // 비교 전에 원자적으로(INCR) 시도 횟수를 올려, 동시 요청이 몰려도 코드 하나당 최대 5번만 비교되게 한다.
        val attempts = countInWindow(SMS_ATTEMPTS_KEY_PREFIX + request.phoneNumber, SMS_CODE_TTL)
        if (attempts > SMS_MAX_VERIFY_ATTEMPTS) {
            redisTemplate.delete(key)
            throw TooManyRequestsException("OTP_ATTEMPTS_EXCEEDED", "인증 시도 횟수를 넘었어요. 인증번호를 다시 받아 주세요.")
        }

        val savedCode = redisTemplate.opsForValue().get(key)
        if (savedCode == null || savedCode != request.code) {
            throw BadRequestException("INVALID_OTP", "인증번호가 올바르지 않거나 만료되었습니다.")
        }
        redisTemplate.delete(key)
        redisTemplate.delete(SMS_ATTEMPTS_KEY_PREFIX + request.phoneNumber)

        val existingMember = memberRepository.findByPhoneNumber(request.phoneNumber)
        val member = existingMember
            ?: memberRepository.save(
                Member(
                    phoneNumber = request.phoneNumber,
                    nickname = "게스트",
                )
            )

        if (member.status != MemberStatus.ACTIVE) {
            throw UnauthorizedException("MEMBER_NOT_ACTIVE", "이용이 제한된 계정입니다.")
        }

        val memberId = requireNotNull(member.id)
        issueWelcomeCouponForNewMember(existingMember, memberId)
        return AuthDto.SocialLoginResponse(
            user = AuthDto.AuthUserResponse.from(member, isGuest = true),
            tokens = issueMemberTokens(memberId, member.role.name),
        )
    }

    // 매장 POS/태블릿 로그인. Member 인증과 완전히 분리된 별도 principal(StoreAccount) — 회원가입 플로우 없이
    // 계정은 ADMIN 전용 POST /stores가 매장 생성과 함께 발급한다(StoreService.createStore).
    fun storeLogin(request: AuthDto.StoreLoginRequest): AuthDto.StoreSessionResponse {
        val storeAccount = storeAccountRepository.findByStoreCode(request.storeCode)
            ?: throw UnauthorizedException("INVALID_CREDENTIALS", "매장 코드 또는 비밀번호가 올바르지 않습니다.")

        if (!passwordEncoder.matches(request.password, storeAccount.password)) {
            throw UnauthorizedException("INVALID_CREDENTIALS", "매장 코드 또는 비밀번호가 올바르지 않습니다.")
        }

        val store = storeRepository.findById(storeAccount.storeId).orElseThrow {
            UnauthorizedException("INVALID_CREDENTIALS", "매장 코드 또는 비밀번호가 올바르지 않습니다.")
        }

        return AuthDto.StoreSessionResponse(
            storeId = storeAccount.storeId.toString(),
            storeName = store.name,
            accessToken = jwtTokenProvider.generateAccessToken(storeAccount.storeId, JwtTokenProvider.ROLE_STORE_ADMIN),
        )
    }

    /**
     * 회원 토큰 쌍을 발급한다. 리프레시 토큰마다 새 기기 세션(jti)을 Redis에 등록하고, 액세스 토큰에도 같은 세션 ID를 넣는다.
     * 등록에 실패하면 503 — 등록 안 된 리프레시 토큰은 refresh에서 거부되므로 발급해도 쓸 수 없다.
     */
    private fun issueMemberTokens(memberId: Long, role: String): AuthDto.LoginResponse {
        val sessionId = UUID.randomUUID().toString()
        tokenRevocationStore.registerSession(memberId, sessionId)
        return AuthDto.LoginResponse(
            accessToken = jwtTokenProvider.generateAccessToken(memberId, role, sessionId),
            refreshToken = jwtTokenProvider.generateRefreshToken(memberId, sessionId),
        )
    }

    // 번호별 발송 한도는 같은 휴대폰이면 하이픈 표기와 상관없이 하나로 센다(010-1234-5678 = 01012345678).
    // 표기마다 따로 세면 같은 번호에 한도의 4배까지 보낼 수 있다.
    private fun phoneDigits(phoneNumber: String): String = phoneNumber.replace("-", "")

    // 고정 윈도 카운터: 첫 증가 때만 만료를 걸어, 윈도가 끝나면 키가 사라지고 0부터 다시 센다.
    private fun countInWindow(key: String, window: Duration): Long {
        val count = redisTemplate.opsForValue().increment(key) ?: 1L
        if (count == 1L) {
            redisTemplate.expire(key, window)
        }
        return count
    }

    // socialLogin/verifySms 둘 다 find-or-create 직후 이걸 호출한다 — 재로그인(기존 회원)에는 재발급하지 않는다.
    private fun issueWelcomeCouponForNewMember(existingMember: Member?, memberId: Long) {
        if (existingMember == null) {
            couponService.issueWelcomeCoupon(memberId)
        }
    }
}
