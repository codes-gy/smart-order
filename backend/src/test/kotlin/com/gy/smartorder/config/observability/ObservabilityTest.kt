package com.gy.smartorder.config.observability

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * Prometheus 지표 엔드포인트와 요청 ID(docs/adr/0014).
 * 지표는 공개하지 않는다 — `METRICS_TOKEN`(여기선 test-metrics-token)을 Bearer로 보낸 스크레이퍼만 읽는다.
 */
@SpringBootTest(properties = ["observability.metrics-token=test-metrics-token"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ObservabilityTest @Autowired constructor(
    private val mockMvc: MockMvc,
) {
    @Test
    fun `지표 토큰 없이는 Prometheus 지표를 읽을 수 없다`() {
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer wrong-token"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `지표 토큰이 맞으면 JVM·HTTP 지표와 서비스 지표가 Prometheus 형식으로 나온다`() {
        mockMvc.perform(get("/stores?lat=37.5&lng=127.0")).andExpect(status().isOk)

        val body = mockMvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer test-metrics-token"))
            .andExpect(status().isOk)
            .andReturn().response.contentAsString

        assertThat(body).contains("jvm_memory_used_bytes")
        assertThat(body).contains("http_server_requests_seconds_count")
        assertThat(body).contains("smartorder_refund_attempts_total")
        assertThat(body).contains("smartorder_order_status_changes_total")
        assertThat(body).contains("smartorder_auth_token_rejections_total")
    }

    @Test
    fun `health는 그대로 공개다`() {
        // 테스트에는 Redis가 없어 DOWN(503)일 수 있다. 인증 없이 응답한다는 것만 본다.
        val code = mockMvc.perform(get("/actuator/health")).andReturn().response.status
        assertThat(code).isIn(200, 503)
    }

    @Test
    fun `요청 ID를 받으면 응답에 그대로, 없거나 이상하면 새로 만들어 돌려준다`() {
        mockMvc.perform(get("/stores?lat=37.5&lng=127.0").header("X-Request-Id", "abc-123_DEF"))
            .andExpect(header().string("X-Request-Id", "abc-123_DEF"))

        val generated = mockMvc.perform(get("/stores?lat=37.5&lng=127.0")).andReturn().response.getHeader("X-Request-Id")
        assertThat(generated).matches("[0-9a-f-]{36}")

        val replaced = mockMvc.perform(get("/stores?lat=37.5&lng=127.0").header("X-Request-Id", "bad id with space"))
            .andReturn().response.getHeader("X-Request-Id")
        assertThat(replaced).matches("[0-9a-f-]{36}")
    }
}
