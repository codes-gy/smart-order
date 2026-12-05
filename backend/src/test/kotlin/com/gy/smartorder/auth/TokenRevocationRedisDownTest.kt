package com.gy.smartorder.auth

import com.gy.smartorder.config.passport.JwtTokenProvider
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * Redis에 닿지 못할 때 회원 토큰을 거부하는지(fail-closed, docs/adr/0009) 실제 컨텍스트로 본다.
 * 아무것도 듣지 않는 포트(1)를 Redis로 지정해 연결 거부를 만든다 — Redis 없이도 돈다.
 */
@SpringBootTest(properties = ["spring.data.redis.port=1", "spring.data.redis.connect-timeout=500ms", "spring.data.redis.timeout=500ms"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TokenRevocationRedisDownTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jwt: JwtTokenProvider,
) {
    @Test
    fun `Redis에 닿지 못하면 회원 전용 API는 503이다`() {
        mockMvc.perform(get("/members/me").header("Authorization", "Bearer " + jwt.generateAccessToken(1L, "USER")))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
    }

    @Test
    fun `Redis에 닿지 못해도 공개 API는 익명으로 그대로 동작한다`() {
        mockMvc.perform(get("/stores?lat=37.5&lng=127.0").header("Authorization", "Bearer " + jwt.generateAccessToken(1L, "USER")))
            .andExpect(status().isOk)
    }

    @Test
    fun `Redis에 닿지 못하면 로그아웃은 성공(204)이 아니라 503이다`() {
        // 무효화 시각을 기록하지 못했는데 204를 주면, 사용자는 로그아웃됐다고 믿지만 리프레시 토큰은 Redis가 돌아오면 다시 통한다.
        mockMvc.perform(post("/auth/logout").header("Authorization", "Bearer " + jwt.generateAccessToken(1L, "USER")))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("AUTH_STATE_UNAVAILABLE"))
    }
}
