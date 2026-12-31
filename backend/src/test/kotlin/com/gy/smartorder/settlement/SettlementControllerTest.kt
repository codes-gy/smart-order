package com.gy.smartorder.settlement

import com.gy.smartorder.config.passport.JwtAccessDeniedHandler
import com.gy.smartorder.config.passport.JwtAuthenticationEntryPoint
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.config.security.SecurityConfig
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate

/** 매출은 그 매장만, 맞지 않는 거래는 플랫폼 관리자만 본다. */
@WebMvcTest(SettlementController::class)
@Import(
    SecurityConfig::class, JwtAuthenticationEntryPoint::class, JwtAccessDeniedHandler::class,
    com.gy.smartorder.config.observability.MetricsTokenAuthorizationManager::class,
    io.micrometer.core.instrument.simple.SimpleMeterRegistry::class,
)
class SettlementControllerTest @Autowired constructor(private val mockMvc: MockMvc) {
    @MockitoBean private lateinit var settlements: StoreSettlementRepository
    @MockitoBean private lateinit var issues: ReconciliationIssueRepository
    @MockitoBean private lateinit var jwtTokenProvider: JwtTokenProvider
    @MockitoBean private lateinit var tokenRevocationStore: TokenRevocationStore

    private val from = LocalDate.of(2026, 12, 1)

    private fun auth(id: Long, role: String) =
        authentication(UsernamePasswordAuthenticationToken(id, null, listOf(SimpleGrantedAuthority("ROLE_$role"))))

    private fun url(storeId: Long, from: Any = this.from, to: Any = "2026-12-31") = "/settlements/store/$storeId?from=$from&to=$to"

    @Test
    fun `매장 관리자는 자기 매장의 기간 정산을 본다`() {
        given(settlements.findByStoreIdAndBusinessDateBetweenOrderByBusinessDate(5, from, LocalDate.of(2026, 12, 31)))
            .willReturn(listOf(StoreSettlement(1, 5, from, 2, 20_000, 1, 5_000, 450, 14_550)))

        mockMvc.perform(get(url(5)).with(auth(5, "STORE_ADMIN")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].businessDate").value("2026-12-01"))
            .andExpect(jsonPath("$[0].payoutAmount").value(14_550))
    }

    @Test
    fun `다른 매장, 회원, 로그인하지 않은 사람은 볼 수 없다`() {
        mockMvc.perform(get(url(5)).with(auth(6, "STORE_ADMIN"))).andExpect(status().isForbidden)
        mockMvc.perform(get(url(5)).with(auth(5, "USER"))).andExpect(status().isForbidden)
        mockMvc.perform(get(url(5))).andExpect(status().isUnauthorized)
        verifyNoInteractions(settlements)
    }

    @Test
    fun `기간이 거꾸로이거나 93일을 넘으면 400이다`() {
        mockMvc.perform(get(url(5, from, "2026-11-30")).with(auth(5, "STORE_ADMIN"))).andExpect(status().isBadRequest)
        mockMvc.perform(get(url(5, from, from.plusDays(92))).with(auth(5, "STORE_ADMIN"))).andExpect(status().isOk)
        mockMvc.perform(get(url(5, from, from.plusDays(93))).with(auth(5, "STORE_ADMIN"))).andExpect(status().isBadRequest)
    }

    @Test
    fun `맞지 않는 거래는 플랫폼 관리자만 본다`() {
        mockMvc.perform(get("/admin/reconciliation-issues").with(auth(1, "ADMIN"))).andExpect(status().isOk)
        mockMvc.perform(get("/admin/reconciliation-issues").with(auth(1, "STORE_ADMIN"))).andExpect(status().isForbidden)
        mockMvc.perform(get("/admin/reconciliation-issues").with(auth(1, "USER"))).andExpect(status().isForbidden)
    }
}
