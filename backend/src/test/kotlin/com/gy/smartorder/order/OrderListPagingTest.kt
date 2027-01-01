package com.gy.smartorder.order

import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.LocalTime
import java.util.Date

/** 주문 목록은 커서로 나눠 읽는다. 쌓인 주문 수와 상관없이 쿼리 수와 읽는 행 수가 한 쪽 분량으로 유지돼야 한다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderListPagingTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val objectMapper: ObjectMapper,
    private val orderRepository: OrderRepository,
    private val storeRepository: StoreRepository,
    private val jwtTokenProvider: JwtTokenProvider,
    entityManagerFactory: EntityManagerFactory,
) {
    /** 토큰 무효화 확인은 Redis가 필요해 대신한다([OrderFlowIntegrationTest]와 같다). */
    @MockitoBean
    private lateinit var tokenRevocationStore: TokenRevocationStore

    private val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
    private val memberId = System.nanoTime()
    private lateinit var store: Store

    @BeforeEach
    fun setUp() {
        given(tokenRevocationStore.check(anyLong(), any(Date::class.java) ?: Date(), any()))
            .willReturn(TokenRevocationStore.Status.VALID)
        store = newStore()
    }

    private fun newStore() = storeRepository.save(
        Store(
            name = "목록점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
            businessNumber = "PG-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
            openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
        ),
    )

    private fun newOrder(status: OrderStatus = OrderStatus.PENDING, store: Store = this.store, member: Long = memberId): Long {
        val order = Order(store = store, memberId = member, totalPrice = 9000, status = status, idempotencyKey = "pg-${System.nanoTime()}")
        order.addOrderItem(OrderItem(menuId = 1, menuName = "아메리카노", price = 4000, quantity = 1))
        order.addOrderItem(OrderItem(menuId = 2, menuName = "라떼", price = 5000, quantity = 1))
        return orderRepository.save(order).id
    }

    private fun read(path: String, token: String): JsonNode = objectMapper.readTree(
        mockMvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk)
            .andReturn().response.contentAsString,
    )

    private fun mine(query: String = "") = read("/orders/me$query", jwtTokenProvider.generateAccessToken(memberId, "USER"))
    private fun queue(query: String = "") =
        read("/orders/store/${store.id}$query", jwtTokenProvider.generateAccessToken(store.id, JwtTokenProvider.ROLE_STORE_ADMIN))

    private fun ids(page: JsonNode) = (page["result"] as Iterable<JsonNode>).map { it["orderId"].asString().toLong() }
    private fun next(page: JsonNode) = page["meta"]["nextCursor"].asString()

    private fun <T> countStatements(block: () -> T): Long {
        statistics.isStatisticsEnabled = true
        statistics.clear()
        block()
        return statistics.prepareStatementCount.also { statistics.isStatisticsEnabled = false }
    }

    @Test
    fun `내 주문은 최신순으로 나눠 오고 이어 읽으면 빠지거나 겹치지 않는다`() {
        val saved = List(25) { newOrder() }.reversed()
        newOrder(member = memberId + 1)

        val first = mine()
        assertThat(ids(first)).isEqualTo(saved.take(20))
        assertThat(first["meta"]["hasNext"].asBoolean()).isTrue()
        newOrder() // 쪽을 넘기는 사이에 새 주문이 들어와도 다음 쪽은 밀리지 않는다

        val second = mine("?cursor=${next(first)}")
        assertThat(ids(second)).isEqualTo(saved.drop(20))
        assertThat(second["meta"]["hasNext"].asBoolean()).isFalse()
        assertThat(second["meta"]["nextCursor"].isNull).isTrue()
        assertThat(second["result"][0]["itemsSummary"].asString()).isEqualTo("아메리카노 외 1건")
    }

    @Test
    fun `주문이 한 쪽에 딱 맞으면 다음 쪽이 없고, 주문이 없으면 빈 목록이다`() {
        assertThat(ids(mine())).isEmpty()

        repeat(3) { newOrder() }

        assertThat(mine("?limit=3")["meta"]["hasNext"].asBoolean()).isFalse()
        assertThat(mine("?limit=2")["meta"]["hasNext"].asBoolean()).isTrue()
    }

    @Test
    fun `한 번에 50건까지만 주고, 숫자가 아닌 커서는 400이다`() {
        repeat(51) { newOrder() }

        assertThat(ids(mine("?limit=1000"))).hasSize(50)
        assertThat(ids(mine("?limit=0"))).hasSize(1)
        mockMvc.perform(
            get("/orders/me?cursor=abc").header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(memberId, "USER")}"),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `매장 목록은 여러 상태를 골라 나눠 읽을 수 있고 다른 매장 주문은 섞이지 않는다`() {
        val old = newOrder(OrderStatus.PENDING)
        repeat(5) { newOrder(OrderStatus.PICKED_UP) }
        val ready = newOrder(OrderStatus.READY)
        newOrder(store = newStore())

        assertThat(ids(queue("?status=PENDING&status=READY"))).containsExactly(ready, old)
        val first = queue("?status=PENDING&status=READY&limit=1")
        assertThat(ids(first)).containsExactly(ready)
        assertThat(ids(queue("?status=PENDING&status=READY&limit=1&cursor=${next(first)}"))).containsExactly(old)
        assertThat(ids(queue("?status=READY"))).containsExactly(ready)
        assertThat(ids(queue())).hasSize(7)
    }

    @Test
    fun `쌓인 주문이 늘어도 목록 한 쪽을 읽는 쿼리 수는 같다`() {
        repeat(2) { newOrder() }
        val few = countStatements { mine() } to countStatements { queue() }

        repeat(120) { newOrder(store = if (it % 3 == 0) newStore() else store) }
        val many = countStatements { mine() } to countStatements { queue() }

        assertThat(many).isEqualTo(few)
        assertThat(many.first).isLessThanOrEqualTo(3) // 주문, 매장, 주문 항목
    }
}
