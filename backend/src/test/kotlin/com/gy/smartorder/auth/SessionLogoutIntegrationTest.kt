package com.gy.smartorder.auth

import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreAccount
import com.gy.smartorder.store.StoreAccountRepository
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.LocalTime

/**
 * 기기별 로그아웃(리프레시 토큰 jti 세션)과 매장 관리자 토큰 무효화를 실제 Redis로 본다(docs/adr/0010, 0011).
 *   docker run -d --name so4-redis -p 26051:6379 redis:7-alpine
 *   SMARTORDER_IT_REDIS_PORT=26051 ./gradlew test --tests '*SessionLogoutIntegrationTest'
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "SMARTORDER_IT_REDIS_PORT", matches = "[0-9]+")
class SessionLogoutIntegrationTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val objectMapper: ObjectMapper,
    private val storeRepository: StoreRepository,
    private val storeAccountRepository: StoreAccountRepository,
    private val passwordEncoder: PasswordEncoder,
) {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun redis(registry: DynamicPropertyRegistry) {
            registry.add("spring.data.redis.port") { System.getenv("SMARTORDER_IT_REDIS_PORT") }
        }
    }

    private data class Tokens(val access: String, val refresh: String)

    private fun tokensOf(body: String): Tokens {
        val json = objectMapper.readTree(body)
        return Tokens(json["accessToken"].asText(), json["refreshToken"].asText())
    }

    /** 같은 계정으로 두 기기에서 로그인한 상태를 만든다. */
    private fun twoDevices(): Pair<Tokens, Tokens> {
        val email = "device-${System.nanoTime()}@example.com"
        mockMvc.perform(
            post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"$email","password":"password123","nickname":"기기"}"""),
        ).andExpect(status().isCreated)
        fun login() = tokensOf(
            mockMvc.perform(
                post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content("""{"email":"$email","password":"password123"}"""),
            ).andExpect(status().isOk).andReturn().response.contentAsString,
        )
        return login() to login()
    }

    private fun me(access: String) = mockMvc.perform(get("/members/me").header("Authorization", "Bearer $access"))

    private fun refresh(refresh: String) = mockMvc.perform(
        post("/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("""{"refreshToken":"$refresh"}"""),
    )

    private fun newAccessFrom(refresh: String): String =
        objectMapper.readTree(refresh(refresh).andExpect(status().isOk).andReturn().response.contentAsString)["accessToken"].asText()

    @Test
    fun `리프레시 토큰을 보내 로그아웃하면 그 기기만 끊기고 다른 기기는 그대로다`() {
        val (phone, tablet) = twoDevices()
        val phoneRefreshed = newAccessFrom(phone.refresh)

        mockMvc.perform(
            post("/auth/logout").header("Authorization", "Bearer ${phone.access}")
                .contentType(MediaType.APPLICATION_JSON).content("""{"refreshToken":"${phone.refresh}"}"""),
        ).andExpect(status().isNoContent)

        refresh(phone.refresh).andExpect(status().isUnauthorized)
        me(phone.access).andExpect(status().isUnauthorized)
        // 그 리프레시 토큰으로 받은 액세스 토큰도 같은 세션이라 함께 끊긴다.
        me(phoneRefreshed).andExpect(status().isUnauthorized)

        refresh(tablet.refresh).andExpect(status().isOk)
        me(tablet.access).andExpect(status().isOk)
    }

    @Test
    fun `액세스 토큰이 만료돼 없어도 리프레시 토큰만으로 그 기기를 로그아웃할 수 있다`() {
        val (phone, _) = twoDevices()

        mockMvc.perform(
            post("/auth/logout").contentType(MediaType.APPLICATION_JSON).content("""{"refreshToken":"${phone.refresh}"}"""),
        ).andExpect(status().isNoContent)

        refresh(phone.refresh).andExpect(status().isUnauthorized)
    }

    @Test
    fun `전체 로그아웃은 모든 기기의 토큰을 끊는다`() {
        val (phone, tablet) = twoDevices()

        mockMvc.perform(post("/auth/logout-all").header("Authorization", "Bearer ${phone.access}"))
            .andExpect(status().isNoContent)

        refresh(phone.refresh).andExpect(status().isUnauthorized)
        refresh(tablet.refresh).andExpect(status().isUnauthorized)
        me(tablet.access).andExpect(status().isUnauthorized)
    }

    @Test
    fun `전체 로그아웃은 회원 토큰 없이는 401이다`() {
        mockMvc.perform(post("/auth/logout-all")).andExpect(status().isUnauthorized)
    }

    private data class StoreFixture(val storeId: Long, val storeCode: String)

    private fun newStore(password: String): StoreFixture {
        val store = storeRepository.save(
            Store(
                name = "무효화점",
                address = "서울시 강남구",
                phone = "02-0000-0000",
                status = StoreStatus.OPEN,
                businessNumber = "SL-${System.nanoTime()}",
                latitude = 37.5,
                longitude = 127.0,
                openTime = LocalTime.of(9, 0),
                closeTime = LocalTime.of(22, 0),
            ),
        )
        val code = "store-${System.nanoTime()}"
        storeAccountRepository.save(StoreAccount(storeId = store.id, storeCode = code, password = passwordEncoder.encode(password)!!))
        return StoreFixture(store.id, code)
    }

    private fun storeLogin(code: String, password: String) = mockMvc.perform(
        post("/auth/store-login").contentType(MediaType.APPLICATION_JSON)
            .content("""{"storeCode":"$code","password":"$password"}"""),
    )

    private fun storeToken(code: String, password: String): String =
        objectMapper.readTree(storeLogin(code, password).andExpect(status().isOk).andReturn().response.contentAsString)["accessToken"].asText()

    private fun storeOrders(fixture: StoreFixture, token: String) =
        mockMvc.perform(get("/orders/store/${fixture.storeId}").header("Authorization", "Bearer $token"))

    @Test
    fun `매장 관리자가 로그아웃하면 그 전에 발급된 매장 토큰이 401이다`() {
        val fixture = newStore("store-pass-1")
        val token = storeToken(fixture.storeCode, "store-pass-1")
        storeOrders(fixture, token).andExpect(status().isOk)

        mockMvc.perform(post("/auth/store-logout").header("Authorization", "Bearer $token"))
            .andExpect(status().isNoContent)

        storeOrders(fixture, token).andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"))
    }

    @Test
    fun `매장 비밀번호를 바꾸면 기존 매장 토큰이 끊기고 새 비밀번호로만 로그인된다`() {
        val fixture = newStore("store-pass-1")
        val token = storeToken(fixture.storeCode, "store-pass-1")

        mockMvc.perform(
            patch("/auth/store-password").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"currentPassword":"store-pass-1","newPassword":"store-pass-2"}"""),
        ).andExpect(status().isNoContent)

        storeOrders(fixture, token).andExpect(status().isUnauthorized)
        storeLogin(fixture.storeCode, "store-pass-1").andExpect(status().isUnauthorized)
        storeLogin(fixture.storeCode, "store-pass-2").andExpect(status().isOk)
    }

    @Test
    fun `현재 비밀번호가 틀리면 매장 비밀번호를 바꾸지 않는다`() {
        val fixture = newStore("store-pass-1")
        val token = storeToken(fixture.storeCode, "store-pass-1")

        mockMvc.perform(
            patch("/auth/store-password").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"currentPassword":"wrong-pass","newPassword":"store-pass-2"}"""),
        ).andExpect(status().isUnauthorized)

        storeOrders(fixture, token).andExpect(status().isOk)
    }
}
