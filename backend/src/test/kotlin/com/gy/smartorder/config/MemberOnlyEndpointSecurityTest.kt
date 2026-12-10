package com.gy.smartorder.config

import com.gy.smartorder.config.passport.JwtAccessDeniedHandler
import com.gy.smartorder.config.passport.JwtAuthenticationEntryPoint
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.config.security.SecurityConfig
import com.gy.smartorder.member.MemberController
import com.gy.smartorder.member.MemberService
import com.gy.smartorder.order.OrderController
import com.gy.smartorder.order.OrderCreationService
import com.gy.smartorder.order.OrderService
import com.gy.smartorder.payment.PaymentController
import com.gy.smartorder.payment.PaymentService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * STORE_ADMIN 토큰의 subject는 storeId라서, principal을 memberId로 쓰는 회원 전용 API에 그대로 들어오면
 * 같은 번호의 무관한 회원으로 동작해 버린다. 회원 전용 API는 USER/ADMIN 역할만 통과해야 한다.
 */
@WebMvcTest(controllers = [MemberController::class, OrderController::class, PaymentController::class])
@Import(
    SecurityConfig::class, JwtAuthenticationEntryPoint::class, JwtAccessDeniedHandler::class,
    // 4차: SecurityConfig가 지표 토큰 검사기를, JwtAuthenticationFilter가 MeterRegistry를 요구한다(슬라이스엔 없음).
    com.gy.smartorder.config.observability.MetricsTokenAuthorizationManager::class,
    io.micrometer.core.instrument.simple.SimpleMeterRegistry::class,
)
class MemberOnlyEndpointSecurityTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @MockitoBean
    private lateinit var memberService: MemberService

    @MockitoBean
    private lateinit var orderService: OrderService

    @MockitoBean
    private lateinit var orderCreationService: OrderCreationService

    @MockitoBean
    private lateinit var paymentService: PaymentService

    @MockitoBean
    private lateinit var jwtTokenProvider: JwtTokenProvider

    // JwtAuthenticationFilter의 회원 토큰 무효화 확인(Redis). 슬라이스엔 Redis가 없어 mock으로 채운다.
    @MockitoBean
    private lateinit var tokenRevocationStore: TokenRevocationStore

    private fun auth(id: Long, role: String) =
        authentication(UsernamePasswordAuthenticationToken(id, null, listOf(SimpleGrantedAuthority("ROLE_$role"))))

    @Test
    fun `매장 관리자 토큰으로 내 정보 조회를 하면 403이다`() {
        mockMvc.perform(get("/members/me").with(auth(5L, "STORE_ADMIN")))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("FORBIDDEN"))
        verifyNoInteractions(memberService)
    }

    @Test
    fun `매장 관리자 토큰으로 회원 탈퇴를 하면 403이고 탈퇴 처리가 일어나지 않는다`() {
        mockMvc.perform(delete("/members/me").with(auth(5L, "STORE_ADMIN")))
            .andExpect(status().isForbidden)
        verifyNoInteractions(memberService)
    }

    @Test
    fun `매장 관리자 토큰으로 쿠폰 리워드 조회를 하면 403이다`() {
        mockMvc.perform(get("/members/coupons").with(auth(5L, "STORE_ADMIN")))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/members/rewards").with(auth(5L, "STORE_ADMIN")))
            .andExpect(status().isForbidden)
        verifyNoInteractions(memberService)
    }

    @Test
    fun `매장 관리자 토큰으로 주문 생성을 하면 403이다`() {
        mockMvc.perform(
            post("/orders")
                .with(auth(5L, "STORE_ADMIN"))
                .header("X-Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"storeId":1,"items":[{"menuId":1,"quantity":1}],"packagingType":"TAKE_OUT","useStamp":true}"""),
        ).andExpect(status().isForbidden)
        verifyNoInteractions(orderService)
        verifyNoInteractions(orderCreationService)
    }

    @Test
    fun `매장 관리자 토큰으로 결제 승인을 하면 403이다`() {
        mockMvc.perform(
            post("/payments/confirm")
                .with(auth(5L, "STORE_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"orderId":1,"paymentKey":"pk","amount":1000}"""),
        ).andExpect(status().isForbidden)
        verifyNoInteractions(paymentService)
    }

    @Test
    fun `회원 토큰으로는 내 정보 조회가 그대로 동작한다`() {
        mockMvc.perform(get("/members/me").with(auth(5L, "USER")))
            .andExpect(status().isOk)
        verify(memberService).getMe(5L)
    }
}
