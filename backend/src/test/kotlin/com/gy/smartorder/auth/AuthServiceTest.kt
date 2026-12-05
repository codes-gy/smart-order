package com.gy.smartorder.auth

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.TooManyRequestsException
import com.gy.smartorder.common.exception.UnauthorizedException
import com.gy.smartorder.common.exception.ServiceUnavailableException
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberStatus
import com.gy.smartorder.member.SocialProvider
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.store.StoreAccountRepository
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.auth.oauth.SocialTokenVerifier
import com.gy.smartorder.coupon.CouponService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.util.Date
import java.util.Optional

/**
 * AuthService를 실제 Spring 컨텍스트 없이 Mockito로만 검증하는 순수 단위 테스트.
 * JwtTokenProvider는 시크릿/만료시간 등 `@Value` 설정이 필요해 컨텍스트 없이 인스턴스화하기 번거로워
 * 실제 구현 대신 mock으로 대체하고, 토큰 문자열 자체는 의미 없는 더미로 취급한다.
 */
class AuthServiceTest {

    private lateinit var memberRepository: MemberRepository
    private lateinit var storeAccountRepository: StoreAccountRepository
    private lateinit var storeRepository: StoreRepository
    private lateinit var passwordEncoder: PasswordEncoder
    private lateinit var jwtTokenProvider: JwtTokenProvider
    private lateinit var redisTemplate: StringRedisTemplate
    private lateinit var valueOperations: ValueOperations<String, String>
    private lateinit var kakaoTokenVerifier: SocialTokenVerifier
    private lateinit var couponService: CouponService
    private lateinit var authService: AuthService

    @BeforeEach
    fun setUp() {
        memberRepository = mock(MemberRepository::class.java)
        storeAccountRepository = mock(StoreAccountRepository::class.java)
        storeRepository = mock(StoreRepository::class.java)
        passwordEncoder = mock(PasswordEncoder::class.java)
        jwtTokenProvider = mock(JwtTokenProvider::class.java)
        redisTemplate = mock(StringRedisTemplate::class.java)
        valueOperations = mock(ValueOperations::class.java) as ValueOperations<String, String>
        given(redisTemplate.opsForValue()).willReturn(valueOperations)

        kakaoTokenVerifier = mock(SocialTokenVerifier::class.java)
        given(kakaoTokenVerifier.provider).willReturn(SocialProvider.KAKAO)
        couponService = mock(CouponService::class.java)

        authService = AuthService(
            memberRepository,
            storeAccountRepository,
            storeRepository,
            passwordEncoder,
            jwtTokenProvider,
            redisTemplate,
            TokenRevocationStore(redisTemplate, jwtTokenProvider),
            couponService,
            listOf(kakaoTokenVerifier),
        )
    }

    private fun member(
        id: Long = 1L,
        email: String? = "user@example.com",
        password: String? = "encoded-password",
        nickname: String = "테스터",
        status: MemberStatus = MemberStatus.ACTIVE,
    ) = Member(id = id, email = email, password = password, nickname = nickname, status = status)

    @Test
    fun `회원가입에 성공하면 토큰 쌍을 발급한다`() {
        val request = AuthDto.SignUpRequest(
            email = "new@example.com",
            password = "password123",
            nickname = "신규회원",
            phoneNumber = null,
        )
        given(memberRepository.findByEmail(request.email)).willReturn(null)
        given(passwordEncoder.encode(request.password)).willReturn("encoded-password")
        given(memberRepository.save(any(Member::class.java))).willAnswer { invocation ->
            val saved = invocation.arguments[0] as Member
            Member(id = 1L, email = saved.email, password = saved.password, nickname = saved.nickname)
        }
        given(jwtTokenProvider.generateAccessToken(eq(1L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(1L), anyString() ?: "")).willReturn("refresh-token")

        val response = authService.signup(request)

        assertThat(response.accessToken).isEqualTo("access-token")
        assertThat(response.refreshToken).isEqualTo("refresh-token")
        verify(couponService).issueWelcomeCoupon(1L)
    }

    @Test
    fun `이미 가입된 이메일로 회원가입하면 ConflictException을 던진다`() {
        val request = AuthDto.SignUpRequest(
            email = "user@example.com",
            password = "password123",
            nickname = "회원",
            phoneNumber = null,
        )
        given(memberRepository.findByEmail(request.email)).willReturn(member())

        assertThatThrownBy { authService.signup(request) }
            .isInstanceOf(ConflictException::class.java)
        verify(memberRepository, never()).save(any(Member::class.java))
    }

    @Test
    fun `이메일 비밀번호가 일치하면 로그인에 성공한다`() {
        val request = AuthDto.LoginRequest(email = "user@example.com", password = "raw-password")
        val existing = member()
        given(memberRepository.findByEmail(request.email)).willReturn(existing)
        given(passwordEncoder.matches(request.password, existing.password)).willReturn(true)
        given(jwtTokenProvider.generateAccessToken(eq(1L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(1L), anyString() ?: "")).willReturn("refresh-token")

        val response = authService.login(request)

        assertThat(response.accessToken).isEqualTo("access-token")
        assertThat(response.refreshToken).isEqualTo("refresh-token")
    }

    @Test
    fun `비밀번호가 일치하지 않으면 로그인 시 UnauthorizedException을 던진다`() {
        val request = AuthDto.LoginRequest(email = "user@example.com", password = "wrong-password")
        val existing = member()
        given(memberRepository.findByEmail(request.email)).willReturn(existing)
        given(passwordEncoder.matches(request.password, existing.password)).willReturn(false)

        assertThatThrownBy { authService.login(request) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `탈퇴 처리된 계정은 비밀번호가 맞아도 이메일 로그인 시 UnauthorizedException을 던진다`() {
        val request = AuthDto.LoginRequest(email = "user@example.com", password = "raw-password")
        val existing = member(status = MemberStatus.INACTIVE)
        given(memberRepository.findByEmail(request.email)).willReturn(existing)
        given(passwordEncoder.matches(request.password, existing.password)).willReturn(true)

        assertThatThrownBy { authService.login(request) }
            .isInstanceOf(UnauthorizedException::class.java)
        verify(jwtTokenProvider, never()).generateAccessToken(anyLong(), anyString(), any())
    }

    @Test
    fun `소셜 SMS 전용 계정으로 이메일 로그인을 시도하면 UnauthorizedException을 던진다`() {
        val request = AuthDto.LoginRequest(email = "social@example.com", password = "anything")
        given(memberRepository.findByEmail(request.email)).willReturn(member(email = "social@example.com", password = null))

        assertThatThrownBy { authService.login(request) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `존재하지 않는 이메일로 로그인하면 UnauthorizedException을 던진다`() {
        given(memberRepository.findByEmail("none@example.com")).willReturn(null)

        assertThatThrownBy {
            authService.login(AuthDto.LoginRequest(email = "none@example.com", password = "password"))
        }.isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `소셜 토큰 검증에 성공하면 검증된 socialId로 회원을 조회하고 토큰을 발급한다`() {
        val request = AuthDto.SocialLoginRequest(provider = SocialProvider.KAKAO, accessToken = "kakao-access-token")
        given(kakaoTokenVerifier.verify("kakao-access-token")).willReturn("verified-kakao-id")
        val existing = member(email = null, password = null)
        given(memberRepository.findBySocialProviderAndSocialId(SocialProvider.KAKAO, "verified-kakao-id"))
            .willReturn(existing)
        given(jwtTokenProvider.generateAccessToken(eq(1L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(1L), anyString() ?: "")).willReturn("refresh-token")

        val response = authService.socialLogin(request)

        assertThat(response.tokens.accessToken).isEqualTo("access-token")
        verify(memberRepository, never()).save(any(Member::class.java))
        verify(couponService, never()).issueWelcomeCoupon(anyLong())
    }

    @Test
    fun `소셜 토큰 검증에 성공했지만 신규 회원이면 회원을 생성하고 웰컴 쿠폰을 발급한다`() {
        val request = AuthDto.SocialLoginRequest(provider = SocialProvider.KAKAO, accessToken = "kakao-access-token")
        given(kakaoTokenVerifier.verify("kakao-access-token")).willReturn("new-kakao-id")
        given(memberRepository.findBySocialProviderAndSocialId(SocialProvider.KAKAO, "new-kakao-id"))
            .willReturn(null)
        given(memberRepository.save(any(Member::class.java))).willAnswer { invocation ->
            val saved = invocation.arguments[0] as Member
            Member(
                id = 2L,
                socialProvider = saved.socialProvider,
                socialId = saved.socialId,
                nickname = saved.nickname,
            )
        }
        given(jwtTokenProvider.generateAccessToken(eq(2L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(2L), anyString() ?: "")).willReturn("refresh-token")

        authService.socialLogin(request)

        verify(couponService).issueWelcomeCoupon(2L)
    }

    @Test
    fun `소셜 토큰 검증에 실패하면 UnauthorizedException이 그대로 전파된다`() {
        val request = AuthDto.SocialLoginRequest(provider = SocialProvider.KAKAO, accessToken = "forged-token")
        given(kakaoTokenVerifier.verify("forged-token"))
            .willThrow(UnauthorizedException("INVALID_SOCIAL_TOKEN", "소셜 로그인 토큰이 유효하지 않습니다."))

        assertThatThrownBy { authService.socialLogin(request) }
            .isInstanceOf(UnauthorizedException::class.java)
        verifyNoInteractions(memberRepository)
    }

    @Test
    fun `지원하지 않는 소셜 제공자면 BadRequestException을 던진다`() {
        val request = AuthDto.SocialLoginRequest(provider = SocialProvider.GOOGLE, accessToken = "token")

        assertThatThrownBy { authService.socialLogin(request) }
            .isInstanceOf(BadRequestException::class.java)
    }

    @Test
    fun `SMS 인증 성공 시 신규 회원이면 게스트 회원을 생성하고 웰컴 쿠폰을 발급한다`() {
        val request = AuthDto.VerifySmsRequest(phoneNumber = "010-1234-5678", code = "1234")
        given(valueOperations.get("sms:auth:010-1234-5678")).willReturn("1234")
        given(memberRepository.findByPhoneNumber("010-1234-5678")).willReturn(null)
        given(memberRepository.save(any(Member::class.java))).willAnswer { invocation ->
            val saved = invocation.arguments[0] as Member
            Member(id = 3L, phoneNumber = saved.phoneNumber, nickname = saved.nickname)
        }
        given(jwtTokenProvider.generateAccessToken(eq(3L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(3L), anyString() ?: "")).willReturn("refresh-token")

        authService.verifySms(request)

        verify(couponService).issueWelcomeCoupon(3L)
    }

    @Test
    fun `SMS 인증 성공 시 기존 회원이면 웰컴 쿠폰을 다시 발급하지 않는다`() {
        val request = AuthDto.VerifySmsRequest(phoneNumber = "010-1234-5678", code = "1234")
        given(valueOperations.get("sms:auth:010-1234-5678")).willReturn("1234")
        given(memberRepository.findByPhoneNumber("010-1234-5678")).willReturn(member(email = null, password = null))
        given(jwtTokenProvider.generateAccessToken(eq(1L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(1L), anyString() ?: "")).willReturn("refresh-token")

        authService.verifySms(request)

        verify(memberRepository, never()).save(any(Member::class.java))
        verify(couponService, never()).issueWelcomeCoupon(anyLong())
    }

    @Test
    fun `SMS 인증번호가 틀리면 INVALID_OTP이고 번호별 시도 횟수를 코드 유효시간 동안 센다`() {
        val request = AuthDto.VerifySmsRequest(phoneNumber = "010-1234-5678", code = "0000")
        given(valueOperations.increment("sms:auth:attempts:010-1234-5678")).willReturn(1L)
        given(valueOperations.get("sms:auth:010-1234-5678")).willReturn("1234")

        assertThatThrownBy { authService.verifySms(request, "1.2.3.4") }
            .isInstanceOf(BadRequestException::class.java)
            .hasFieldOrPropertyWithValue("code", "INVALID_OTP")

        verify(redisTemplate).expire("sms:auth:attempts:010-1234-5678", Duration.ofMinutes(3))
        verify(redisTemplate, never()).delete("sms:auth:010-1234-5678")
        verifyNoInteractions(memberRepository)
    }

    @Test
    fun `SMS 인증을 5번 넘게 시도하면 맞는 코드여도 거부하고 인증번호를 지운다`() {
        val request = AuthDto.VerifySmsRequest(phoneNumber = "010-1234-5678", code = "1234")
        given(valueOperations.increment("sms:auth:attempts:010-1234-5678")).willReturn(6L)
        given(valueOperations.get("sms:auth:010-1234-5678")).willReturn("1234")

        assertThatThrownBy { authService.verifySms(request, "1.2.3.4") }
            .isInstanceOf(TooManyRequestsException::class.java)
            .hasFieldOrPropertyWithValue("code", "OTP_ATTEMPTS_EXCEEDED")

        verify(redisTemplate).delete("sms:auth:010-1234-5678")
        verifyNoInteractions(memberRepository)
    }

    @Test
    fun `같은 IP에서 SMS 인증 요청이 한도를 넘으면 코드를 비교하지 않고 거부한다`() {
        val request = AuthDto.VerifySmsRequest(phoneNumber = "010-1234-5678", code = "1234")
        given(valueOperations.increment("sms:verify:ip:1.2.3.4")).willReturn(31L)

        assertThatThrownBy { authService.verifySms(request, "1.2.3.4") }
            .isInstanceOf(TooManyRequestsException::class.java)

        verify(valueOperations, never()).get("sms:auth:010-1234-5678")
        verifyNoInteractions(memberRepository)
    }

    @Test
    fun `같은 번호로 SMS 발송이 한 시간에 5번을 넘으면 거부하고 코드를 새로 만들지 않는다`() {
        given(valueOperations.increment("sms:send:phone:01012345678")).willReturn(6L)

        assertThatThrownBy { authService.sendSms(AuthDto.SendSmsRequest("010-1234-5678"), "1.2.3.4") }
            .isInstanceOf(TooManyRequestsException::class.java)
            .hasFieldOrPropertyWithValue("code", "SMS_RATE_LIMITED")

        verify(valueOperations, never()).set(eq("sms:auth:010-1234-5678"), anyString(), any(Duration::class.java))
    }

    @Test
    fun `하이픈 유무만 다른 같은 번호도 발송 한도를 함께 쓴다`() {
        // 01012345678로 이미 5번 보냈다면 010-1234-5678(같은 휴대폰)로 6번째를 보낼 수 없어야 한다.
        given(valueOperations.increment("sms:send:phone:01012345678")).willReturn(6L)

        assertThatThrownBy { authService.sendSms(AuthDto.SendSmsRequest("010-1234-5678"), "1.2.3.4") }
            .isInstanceOf(TooManyRequestsException::class.java)
            .hasFieldOrPropertyWithValue("code", "SMS_RATE_LIMITED")
    }

    @Test
    fun `같은 IP에서 SMS 발송이 한 시간에 20번을 넘으면 거부한다`() {
        given(valueOperations.increment("sms:send:phone:01012345678")).willReturn(1L)
        given(valueOperations.increment("sms:send:ip:1.2.3.4")).willReturn(21L)

        assertThatThrownBy { authService.sendSms(AuthDto.SendSmsRequest("010-1234-5678"), "1.2.3.4") }
            .isInstanceOf(TooManyRequestsException::class.java)

        verify(valueOperations, never()).set(eq("sms:auth:010-1234-5678"), anyString(), any(Duration::class.java))
    }

    @Test
    fun `SMS를 새로 발송하면 인증번호를 저장하고 이전 시도 횟수를 초기화한다`() {
        given(valueOperations.increment("sms:send:phone:01012345678")).willReturn(1L)
        given(valueOperations.increment("sms:send:ip:1.2.3.4")).willReturn(1L)

        authService.sendSms(AuthDto.SendSmsRequest("010-1234-5678"), "1.2.3.4")

        verify(valueOperations).set(eq("sms:auth:010-1234-5678"), anyString(), eq(Duration.ofMinutes(3)))
        verify(redisTemplate).delete("sms:auth:attempts:010-1234-5678")
        verify(redisTemplate).expire("sms:send:phone:01012345678", Duration.ofHours(1))
    }

    @Test
    fun `유효한 리프레시 토큰으로 새 액세스 토큰을 발급한다`() {
        val token = "valid-refresh-token"
        val existing = member()
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(memberRepository.findById(1L)).willReturn(Optional.of(existing))
        given(jwtTokenProvider.getIssuedAt(token)).willReturn(Date(1_000L))
        given(valueOperations.get("auth:logout:1")).willReturn(null)
        given(jwtTokenProvider.generateAccessToken(1L, "USER")).willReturn("new-access-token")

        val response = authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))

        assertThat(response.accessToken).isEqualTo("new-access-token")
    }

    @Test
    fun `유효하지 않은 리프레시 토큰이면 UnauthorizedException을 던진다`() {
        val token = "invalid-token"
        given(jwtTokenProvider.validateToken(token)).willReturn(false)

        assertThatThrownBy {
            authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))
        }.isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `access 타입 토큰으로 refresh를 호출하면 UnauthorizedException을 던진다`() {
        val token = "access-token-used-as-refresh"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS)

        assertThatThrownBy {
            authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))
        }.isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `로그아웃 시점 이전에 발급된 리프레시 토큰은 무효화된다`() {
        val token = "refresh-token-before-logout"
        val existing = member()
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(memberRepository.findById(1L)).willReturn(Optional.of(existing))
        given(jwtTokenProvider.getIssuedAt(token)).willReturn(Date(1_000L))
        given(valueOperations.get("auth:logout:1")).willReturn("2000")

        assertThatThrownBy {
            authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))
        }.isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `로그아웃 상태를 Redis에서 확인하지 못하면 리프레시를 거부하고 503을 던진다`() {
        val token = "refresh-token-redis-down"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(memberRepository.findById(1L)).willReturn(Optional.of(member()))
        given(jwtTokenProvider.getIssuedAt(token)).willReturn(Date(1_000L))
        given(valueOperations.get("auth:logout:1")).willThrow(RedisConnectionFailureException("down"))

        assertThatThrownBy {
            authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))
        }.isInstanceOf(ServiceUnavailableException::class.java)
        verify(jwtTokenProvider, never()).generateAccessToken(anyLong(), anyString(), any())
    }

    @Test
    fun `탈퇴한 회원의 리프레시 토큰은 거부된다`() {
        val token = "refresh-token-inactive-member"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(memberRepository.findById(1L)).willReturn(Optional.of(member(status = MemberStatus.INACTIVE)))

        assertThatThrownBy {
            authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token))
        }.isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `로그아웃하면 해당 회원의 로그아웃 시점이 Redis에 기록된다`() {
        given(jwtTokenProvider.accessTokenTtlMillis()).willReturn(3_600_000L)
        given(jwtTokenProvider.refreshTokenTtlMillis()).willReturn(1_209_600_000L)

        authService.logout(1L)

        verify(valueOperations).set(eq("auth:logout:1"), anyString(), eq(Duration.ofMillis(1_209_600_000L)))
    }

    @Test
    fun `principal이 없으면 로그아웃은 아무 것도 하지 않는다`() {
        authService.logout(null)

        verify(redisTemplate, never()).opsForValue()
    }

    @Test
    fun `로그인하면 기기 세션을 등록하고 같은 세션 ID를 리프레시 jti와 액세스 sid에 넣는다`() {
        val existing = member()
        given(memberRepository.findByEmail("user@example.com")).willReturn(existing)
        given(passwordEncoder.matches("password123", "encoded-password")).willReturn(true)
        given(jwtTokenProvider.refreshTokenTtlMillis()).willReturn(1_209_600_000L)
        given(jwtTokenProvider.generateAccessToken(eq(1L), eq("USER") ?: "USER", anyString() ?: "")).willReturn("access-token")
        given(jwtTokenProvider.generateRefreshToken(eq(1L), anyString() ?: "")).willReturn("refresh-token")

        authService.login(AuthDto.LoginRequest("user@example.com", "password123"))

        val sessionKey = org.mockito.ArgumentCaptor.forClass(String::class.java)
        verify(valueOperations).set(sessionKey.capture() ?: "", eq("1") ?: "1", eq(Duration.ofMillis(1_209_600_000L)) ?: Duration.ZERO)
        val sessionId = sessionKey.value.removePrefix("auth:session:")
        verify(jwtTokenProvider).generateRefreshToken(1L, sessionId)
        verify(jwtTokenProvider).generateAccessToken(1L, "USER", sessionId)
    }

    @Test
    fun `기기 세션이 끊긴 리프레시 토큰은 거부한다`() {
        val token = "device-refresh-token"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(jwtTokenProvider.getJti(token)).willReturn("s1")
        given(memberRepository.findById(1L)).willReturn(Optional.of(member()))
        given(jwtTokenProvider.getIssuedAt(token)).willReturn(Date(1_000L))
        given(valueOperations.multiGet(listOf("auth:logout:1", "auth:session:s1"))).willReturn(listOf(null, null))

        assertThatThrownBy { authService.refresh(AuthDto.RefreshTokenRequest(refreshToken = token)) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `기기별 로그아웃은 그 리프레시 토큰의 세션만 지우고 전체 로그아웃 시각은 쓰지 않는다`() {
        val token = "device-refresh-token"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getJti(token)).willReturn("s1")

        authService.logoutDevice(token)

        verify(redisTemplate).delete("auth:session:s1")
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration::class.java))
    }

    @Test
    fun `jti가 없는 예전 리프레시 토큰으로 기기별 로그아웃하면 그 회원 전체를 로그아웃한다`() {
        val token = "legacy-refresh-token"
        given(jwtTokenProvider.validateToken(token)).willReturn(true)
        given(jwtTokenProvider.getTokenType(token)).willReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH)
        given(jwtTokenProvider.getSubjectId(token)).willReturn(1L)
        given(jwtTokenProvider.accessTokenTtlMillis()).willReturn(3_600_000L)
        given(jwtTokenProvider.refreshTokenTtlMillis()).willReturn(1_209_600_000L)

        authService.logoutDevice(token)

        verify(valueOperations).set(eq("auth:logout:1") ?: "", anyString(), eq(Duration.ofMillis(1_209_600_000L)) ?: Duration.ZERO)
    }

    @Test
    fun `매장 비밀번호 변경은 현재 비밀번호가 틀리면 저장하지도 토큰을 끊지도 않는다`() {
        val account = com.gy.smartorder.store.StoreAccount(storeId = 9L, storeCode = "s9", password = "encoded-old")
        given(storeAccountRepository.findByStoreId(9L)).willReturn(account)
        given(passwordEncoder.matches("wrong", "encoded-old")).willReturn(false)

        assertThatThrownBy {
            authService.changeStorePassword(9L, AuthDto.StorePasswordChangeRequest("wrong", "new-password"))
        }.isInstanceOf(UnauthorizedException::class.java)

        assertThat(account.password).isEqualTo("encoded-old")
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration::class.java))
    }

    @Test
    fun `매장 비밀번호를 바꾸면 새 해시로 저장하고 그 매장 토큰을 끊는다`() {
        val account = com.gy.smartorder.store.StoreAccount(storeId = 9L, storeCode = "s9", password = "encoded-old")
        given(storeAccountRepository.findByStoreId(9L)).willReturn(account)
        given(passwordEncoder.matches("old-password", "encoded-old")).willReturn(true)
        given(passwordEncoder.encode("new-password")).willReturn("encoded-new")
        given(jwtTokenProvider.accessTokenTtlMillis()).willReturn(3_600_000L)

        authService.changeStorePassword(9L, AuthDto.StorePasswordChangeRequest("old-password", "new-password"))

        assertThat(account.password).isEqualTo("encoded-new")
        verify(valueOperations).set(eq("auth:store-logout:9") ?: "", anyString(), eq(Duration.ofMillis(3_600_000L)) ?: Duration.ZERO)
    }
}
