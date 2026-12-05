package com.gy.smartorder.auth

import tools.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * 실제 Redis로 로그아웃·탈퇴 뒤 그 전에 발급된 액세스·리프레시 토큰이 거부되는지 본다(docs/adr/0009).
 * Redis가 필요해서 `SMARTORDER_IT_REDIS_PORT`가 있을 때만 돈다.
 *   docker run -d --name so-p3-redis -p 25601:6379 redis:7-alpine
 *   SMARTORDER_IT_REDIS_PORT=25601 ./gradlew test --tests '*TokenRevocationIntegrationTest'
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "SMARTORDER_IT_REDIS_PORT", matches = "[0-9]+")
class TokenRevocationIntegrationTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
) {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun redis(registry: DynamicPropertyRegistry) {
            registry.add("spring.data.redis.port") { System.getenv("SMARTORDER_IT_REDIS_PORT") }
        }
    }

    private data class Tokens(val access: String, val refresh: String)

    private fun signup(): Tokens {
        val email = "revoke-${System.nanoTime()}@example.com"
        val body = mockMvc.perform(
            post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"$email","password":"password123","nickname":"무효화"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val json = objectMapper.readTree(body)
        // JWT iat는 초 단위라 무효화와 같은 초에 발급된 토큰도 거부된다. 발급 직후 무효화해도 "이전 발급"이 되도록 그대로 둔다.
        return Tokens(json["accessToken"].asText(), json["refreshToken"].asText())
    }

    private fun me(access: String) = mockMvc.perform(get("/members/me").header("Authorization", "Bearer $access"))

    private fun refresh(refresh: String) = mockMvc.perform(
        post("/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("""{"refreshToken":"$refresh"}"""),
    )

    @Test
    fun `로그아웃하면 그 전에 발급된 액세스·리프레시 토큰이 모두 401이다`() {
        val tokens = signup()
        me(tokens.access).andExpect(status().isOk)

        mockMvc.perform(post("/auth/logout").header("Authorization", "Bearer ${tokens.access}"))
            .andExpect(status().isNoContent)

        me(tokens.access).andExpect(status().isUnauthorized)
        refresh(tokens.refresh).andExpect(status().isUnauthorized)
    }

    @Test
    fun `탈퇴하면 그 전에 발급된 액세스·리프레시 토큰이 모두 401이다`() {
        val tokens = signup()

        mockMvc.perform(delete("/members/me").header("Authorization", "Bearer ${tokens.access}"))
            .andExpect(status().isNoContent)

        me(tokens.access).andExpect(status().isUnauthorized)
        refresh(tokens.refresh).andExpect(status().isUnauthorized)
    }

    /** 측정용: 필터가 회원 요청마다 하는 Redis GET 1회의 지연(같은 PC의 Docker Redis). 단정하지 않고 출력만 한다. */
    @Test
    fun `회원 요청당 추가 Redis GET 지연을 출력한다`() {
        val ops = redisTemplate.opsForValue()
        repeat(500) { ops.get("auth:logout:warmup") }
        val samples = LongArray(5_000) {
            val start = System.nanoTime()
            ops.get("auth:logout:${it % 100}")
            System.nanoTime() - start
        }.sorted()
        fun us(n: Long) = n / 1_000.0
        println(
            "[revocation-lookup] n=${samples.size} avg=${"%.1f".format(samples.average() / 1_000)}us " +
                "p50=${us(samples[samples.size / 2])}us p99=${us(samples[samples.size * 99 / 100])}us max=${us(samples.last())}us",
        )
    }
}
