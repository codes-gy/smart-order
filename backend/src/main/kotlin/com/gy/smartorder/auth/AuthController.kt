package com.gy.smartorder.auth

import com.gy.smartorder.common.exception.ServiceUnavailableException
import com.gy.smartorder.config.passport.JwtAuthenticationFilter
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.auth.AuthDto
import com.gy.smartorder.auth.AuthService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/auth")
class AuthController(
    private val authService: AuthService,
) {

    @PostMapping("/signup")
    fun signup(@Valid @RequestBody req: AuthDto.SignUpRequest): ResponseEntity<AuthDto.LoginResponse> {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.signup(req))
    }

    @PostMapping("/login")
    fun login(@Valid @RequestBody req: AuthDto.LoginRequest): ResponseEntity<AuthDto.LoginResponse> {
        return ResponseEntity.ok(authService.login(req))
    }

    // frontend authApi.socialLogin()이 apiClient로 교체될 때 연동될 엔드포인트
    @PostMapping("/social-login")
    fun socialLogin(@Valid @RequestBody req: AuthDto.SocialLoginRequest): ResponseEntity<AuthDto.SocialLoginResponse> {
        return ResponseEntity.ok(authService.socialLogin(req))
    }

    // /auth/**가 permitAll이라 토큰 없이도 호출할 수 있다 — Authorization 헤더가 있으면
    // JwtAuthenticationFilter가 principal(subjectId)을 채워두고, 없으면 null(AuthService.logout()이 처리).
    // subjectId는 Member 토큰이면 memberId, STORE_ADMIN 토큰이면 storeId라 같은 숫자 공간을 공유한다 —
    // 매장 관리자 토큰(리프레시 토큰 자체가 없어 무효화할 대상도 없음)을 memberId로 착각해 넘기면 우연히
    // 같은 id의 무관한 회원 리프레시 토큰을 무효화시키는 사고가 나므로, role이 STORE_ADMIN이면 로그아웃 처리를 건너뛴다.
    // Redis 장애로 필터가 토큰의 무효화 여부를 확인하지 못하면 authentication이 null이 된다. 그대로 두면 아무것도
    // 기록하지 않고 204를 돌려줘 "로그아웃됐다"고 믿게 되므로, 그 경우는 503으로 실패를 알린다(docs/adr/0009).
    //
    // 본문에 refreshToken이 있으면 그 기기 세션만 끊는다(기기별 로그아웃, docs/adr/0010). 본문이 없으면 예전처럼 전체 로그아웃.
    @PostMapping("/logout")
    fun logout(
        authentication: Authentication?,
        httpRequest: HttpServletRequest,
        @RequestBody(required = false) req: AuthDto.LogoutRequest?,
    ): ResponseEntity<Void> {
        val refreshToken = req?.refreshToken?.takeIf { it.isNotBlank() }
        if (refreshToken != null) {
            authService.logoutDevice(refreshToken)
            return ResponseEntity.noContent().build()
        }
        if (httpRequest.getAttribute(JwtAuthenticationFilter.REJECTION_ATTRIBUTE) == TokenRevocationStore.Status.UNAVAILABLE) {
            throw ServiceUnavailableException("AUTH_STATE_UNAVAILABLE", "인증 상태를 확인할 수 없어요. 잠시 후 다시 시도해 주세요.")
        }
        val isStoreAdmin = authentication?.authorities
            ?.any { it.authority == "ROLE_${JwtTokenProvider.ROLE_STORE_ADMIN}" } ?: false
        val memberId = (authentication?.principal as? Long)?.takeUnless { isStoreAdmin }
        authService.logout(memberId)
        return ResponseEntity.noContent().build()
    }

    /** 모든 기기에서 로그아웃(이 회원의 지금까지 발급된 토큰 전부). 회원 토큰 필요(SecurityConfig). */
    @PostMapping("/logout-all")
    fun logoutAll(authentication: Authentication): ResponseEntity<Void> {
        authService.logout(authentication.principal as Long)
        return ResponseEntity.noContent().build()
    }

    /** 매장 관리자 로그아웃. 그 매장의 지금까지 발급된 매장 토큰을 모두 끊는다. STORE_ADMIN 토큰 필요(SecurityConfig). */
    @PostMapping("/store-logout")
    fun storeLogout(authentication: Authentication): ResponseEntity<Void> {
        authService.storeLogout(authentication.principal as Long)
        return ResponseEntity.noContent().build()
    }

    /** 매장 비밀번호 변경. 성공하면 기존 매장 토큰이 모두 끊겨 다시 로그인해야 한다. */
    @PatchMapping("/store-password")
    fun changeStorePassword(
        authentication: Authentication,
        @Valid @RequestBody req: AuthDto.StorePasswordChangeRequest,
    ): ResponseEntity<Void> {
        authService.changeStorePassword(authentication.principal as Long, req)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/refresh")
    fun refresh(@Valid @RequestBody req: AuthDto.RefreshTokenRequest): ResponseEntity<AuthDto.RefreshResponse> {
        return ResponseEntity.ok(authService.refresh(req))
    }

    @PostMapping("/sms/send")
    fun sendSms(
        @Valid @RequestBody req: AuthDto.SendSmsRequest,
        httpRequest: HttpServletRequest,
    ): ResponseEntity<AuthDto.SendSmsResponse> {
        return ResponseEntity.ok(authService.sendSms(req, httpRequest.remoteAddr))
    }

    @PostMapping("/sms/verify")
    fun verifySms(
        @Valid @RequestBody req: AuthDto.VerifySmsRequest,
        httpRequest: HttpServletRequest,
    ): ResponseEntity<AuthDto.SocialLoginResponse> {
        return ResponseEntity.ok(authService.verifySms(req, httpRequest.remoteAddr))
    }

    // frontend authApi.storeLogin()이 apiClient로 교체될 때 연동될 엔드포인트
    @PostMapping("/store-login")
    fun storeLogin(@Valid @RequestBody req: AuthDto.StoreLoginRequest): ResponseEntity<AuthDto.StoreSessionResponse> {
        return ResponseEntity.ok(authService.storeLogin(req))
    }

}