package com.gy.smartorder.order

import com.gy.smartorder.category.Category
import com.gy.smartorder.category.CategoryRepository
import com.gy.smartorder.config.passport.JwtTokenProvider
import com.gy.smartorder.config.passport.TokenRevocationStore
import com.gy.smartorder.coupon.Coupon
import com.gy.smartorder.coupon.CouponRepository
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.menu.Menu
import com.gy.smartorder.menu.MenuRepository
import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import com.gy.smartorder.support.runConcurrently
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Date

/**
 * 실제 DB(H2, 환경변수로 PostgreSQL) + 실제 JWT 필터·보안 규칙을 거쳐 주문 흐름과 권한 경계, 동시 요청을 본다.
 * Mockito 단위 테스트로는 볼 수 없는 "멱등성 키 경합", "쿠폰 동시 사용", "다른 매장·다른 회원 접근"을 다룬다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderFlowIntegrationTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jwt: JwtTokenProvider,
    private val storeRepository: StoreRepository,
    private val categoryRepository: CategoryRepository,
    private val menuRepository: MenuRepository,
    private val memberRepository: MemberRepository,
    private val couponRepository: CouponRepository,
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val expiryScheduler: UnpaidOrderExpiryScheduler,
) {
    // 이 테스트 프로필엔 Redis가 없다. 회원 토큰 무효화 확인은 무효화 없음(VALID)으로 고정하고,
    // 실제 Redis로 로그아웃·탈퇴 후 거부되는지는 TokenRevocationRedisIntegrationTest가 본다.
    @MockitoBean
    private lateinit var tokenRevocationStore: TokenRevocationStore

    private lateinit var store: Store
    private lateinit var otherStore: Store
    private lateinit var menu: Menu
    private var memberId: Long = 0
    private var otherMemberId: Long = 0

    private fun newStore(name: String) = storeRepository.save(
        Store(
            name = name, address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
            businessNumber = "IT-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
            openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
        ),
    )

    private fun newMember() = memberRepository.save(
        Member(nickname = "통합", phoneNumber = "010${System.nanoTime() % 100_000_000}"),
    ).id!!

    @BeforeEach
    fun setUp() {
        given(tokenRevocationStore.check(anyLong(), any(Date::class.java) ?: Date(), any()))
            .willReturn(TokenRevocationStore.Status.VALID)
        store = newStore("통합 테스트점")
        otherStore = newStore("다른 매장")
        val category = categoryRepository.save(Category(store = store, name = "커피"))
        menu = menuRepository.save(Menu(category = category, name = "아메리카노", price = 4000))
        memberId = newMember()
        otherMemberId = newMember()
    }

    private fun memberToken(id: Long = memberId) = "Bearer " + jwt.generateAccessToken(id, "USER")
    private fun storeToken(s: Store = store) = "Bearer " + jwt.generateAccessToken(s.id, JwtTokenProvider.ROLE_STORE_ADMIN)

    private fun itemJson(menuId: Long = menu.id, quantity: Int = 2) =
        """{"menuId": $menuId, "quantity": $quantity, "optionChoiceIds": []}"""

    private fun orderBody(couponId: Long? = null, items: String = itemJson()) = """
        {"storeId": ${store.id}, "items": [$items],
         "packagingType": "TAKE_OUT", "couponId": ${couponId ?: "null"}, "useStamp": false}
    """.trimIndent()

    private fun createOrder(key: String, couponId: Long? = null, token: String = memberToken(), items: String = itemJson()) =
        mockMvc.perform(
            post("/orders").header("Authorization", token).header("X-Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(orderBody(couponId, items)),
        )

    private fun changeStatus(orderId: Long, status: OrderStatus, token: String = storeToken()) =
        mockMvc.perform(
            patch("/orders/$orderId/status").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content("""{"status":"$status"}"""),
        )

    private fun createdOrderId(key: String): Long = orderRepository.findByIdempotencyKey(key)!!.id

    @Test
    fun `주문부터 픽업까지 한 흐름이 실제 보안 규칙을 거쳐 동작하고 스탬프가 1개 쌓인다`() {
        val key = "flow-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(8000))
        val orderId = createdOrderId(key)
        pay(orderId, 8000).andExpect(status().isCreated)

        listOf(OrderStatus.ACCEPTED, OrderStatus.PREPARING, OrderStatus.READY, OrderStatus.PICKED_UP).forEach {
            changeStatus(orderId, it).andExpect(status().isOk).andExpect(jsonPath("$.status").value(it.name))
        }

        mockMvc.perform(get("/orders/$orderId").header("Authorization", memberToken()))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("PICKED_UP"))
        mockMvc.perform(get("/orders/me").header("Authorization", memberToken()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result[0].orderId").value(orderId.toString()))
            .andExpect(jsonPath("$.result[0].storeName").value("통합 테스트점"))
        assertThat(memberRepository.findById(memberId).get().stampCount).isEqualTo(1)
    }

    @Test
    fun `메뉴 조회는 로그인 없이도 된다`() {
        mockMvc.perform(get("/stores/${store.id}/categories")).andExpect(status().isOk)
        mockMvc.perform(get("/menus").param("categoryId", menu.category.id.toString()))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].name").value("아메리카노"))
    }

    @Test
    fun `권한 경계 - 남의 주문 조회, 다른 매장의 상태 변경, 회원의 상태 변경, 매장 토큰의 주문 생성은 막힌다`() {
        val key = "authz-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)
        val orderId = createdOrderId(key)
        pay(orderId, 8000, token = memberToken(otherMemberId)).andExpect(status().isForbidden)
        cancel(orderId, token = memberToken(otherMemberId)).andExpect(status().isForbidden)
        pay(orderId, 8000).andExpect(status().isCreated)

        mockMvc.perform(get("/orders/$orderId").header("Authorization", memberToken(otherMemberId)))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/orders/$orderId").header("Authorization", storeToken(otherStore)))
            .andExpect(status().isForbidden)
        changeStatus(orderId, OrderStatus.ACCEPTED, token = storeToken(otherStore)).andExpect(status().isForbidden)
        changeStatus(orderId, OrderStatus.ACCEPTED, token = memberToken()).andExpect(status().isForbidden)
        createOrder("authz-store-${System.nanoTime()}", token = storeToken()).andExpect(status().isForbidden)
        mockMvc.perform(get("/orders/me").header("Authorization", storeToken())).andExpect(status().isForbidden)
        mockMvc.perform(get("/orders/store/${store.id}").header("Authorization", storeToken(otherStore)))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/orders/$orderId")).andExpect(status().isUnauthorized)

        assertThat(orderRepository.findById(orderId).get().status).isEqualTo(OrderStatus.PENDING)
    }

    @Test
    fun `같은 멱등성 키로 동시에 여러 번 주문해도 주문은 하나만 생긴다`() {
        val key = "idem-race-${System.nanoTime()}"

        val results = runConcurrently(8) { createOrder(key).andReturn().response.status }

        assertThat(results.map { it.getOrThrow() }).allMatch { it == 201 }
        assertThat(orderRepository.findAll().count { it.idempotencyKey == key }).isEqualTo(1)
    }

    @Test
    fun `같은 멱등성 키로 내용이 다른 주문이 오면 409로 거절하고 처음 주문은 그대로 둔다`() {
        val key = "idem-reuse-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)

        createOrder(key, items = itemJson(quantity = 3))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
            .andExpect(jsonPath("$.orderId").doesNotExist())

        val saved = orderRepository.findAll().single { it.idempotencyKey == key }
        assertThat(saved.totalPrice).isEqualTo(8000)
        // 거절 뒤에도 처음 내용으로 다시 보내면 처음 주문을 돌려받는다
        createOrder(key).andExpect(status().isCreated).andExpect(jsonPath("$.orderId").value(saved.id.toString()))
    }

    @Test
    fun `항목 순서만 바꿔 같은 키로 다시 보내면 처음 주문을 돌려준다`() {
        val latte = menuRepository.save(Menu(category = menu.category, name = "라떼", price = 5000))
        val key = "idem-reorder-${System.nanoTime()}"
        createOrder(key, items = "${itemJson()}, ${itemJson(latte.id, 1)}").andExpect(status().isCreated)

        createOrder(key, items = "${itemJson(latte.id, 1)}, ${itemJson()}")
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.orderId").value(createdOrderId(key).toString()))
    }

    @Test
    fun `지문이 없는 예전 주문은 내용을 비교할 수 없으므로 기존 주문을 돌려준다`() {
        val key = "idem-legacy-${System.nanoTime()}"
        val legacy = orderRepository.save(
            Order(store = store, memberId = memberId, totalPrice = 8000, idempotencyKey = key),
        )

        createOrder(key, items = itemJson(quantity = 3))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.orderId").value(legacy.id.toString()))
            .andExpect(jsonPath("$.totalAmount").value(8000))
    }

    @Test
    fun `같은 키로 내용이 다른 주문이 동시에 오면 하나만 만들어지고 나머지는 409다`() {
        val key = "idem-diff-race-${System.nanoTime()}"

        val responses = runConcurrently(8) { i -> createOrder(key, items = itemJson(quantity = i + 1)).andReturn().response }
            .map { it.getOrThrow() }

        assertThat(responses.count { it.status == 201 }).isEqualTo(1)
        val rejected = responses.filter { it.status != 201 }
        assertThat(rejected).allMatch { it.status == 409 && it.contentAsString.contains("IDEMPOTENCY_KEY_REUSED") }
        // 저장된 주문은 201을 받은 요청의 것이다
        val saved = orderRepository.findAll().single { it.idempotencyKey == key }
        val winner = responses.indexOfFirst { it.status == 201 }
        assertThat(saved.totalPrice).isEqualTo(4000 * (winner + 1))
    }

    @Test
    fun `같은 키와 같은 쿠폰으로 내용이 다른 주문이 동시에 와도 진 쪽은 키 재사용으로 거절된다`() {
        val coupon = couponRepository.save(
            Coupon(memberId = memberId, name = "1,000원", discountAmount = 1000, expiresAt = LocalDateTime.now().plusDays(1)),
        )
        val key = "idem-coupon-race-${System.nanoTime()}"

        val responses = runConcurrently(8) { i ->
            createOrder(key, couponId = coupon.id, items = itemJson(quantity = i + 1)).andReturn().response
        }.map { it.getOrThrow() }

        assertThat(responses.count { it.status == 201 }).isEqualTo(1)
        assertThat(responses.filter { it.status != 201 })
            .allMatch { it.status == 409 && it.contentAsString.contains("IDEMPOTENCY_KEY_REUSED") }
        assertThat(orderRepository.findAll().count { it.idempotencyKey == key }).isEqualTo(1)
    }

    @Test
    fun `같은 쿠폰으로 서로 다른 주문을 동시에 넣으면 하나만 할인되고 나머지는 409다`() {
        val coupon = couponRepository.save(
            Coupon(memberId = memberId, name = "1,000원", discountAmount = 1000, expiresAt = LocalDateTime.now().plusDays(1)),
        )
        val prefix = "coupon-race-${System.nanoTime()}"

        val statuses = runConcurrently(8) { i -> createOrder("$prefix-$i", couponId = coupon.id).andReturn().response.status }
            .map { it.getOrThrow() }

        assertThat(statuses.count { it == 201 }).isEqualTo(1)
        assertThat(statuses.filter { it != 201 }).allMatch { it == 409 }
        val created = orderRepository.findAll().filter { it.idempotencyKey.startsWith(prefix) }
        assertThat(created).hasSize(1)
        assertThat(created.single().totalPrice).isEqualTo(7000)
    }

    private fun validateOrder(items: String) = mockMvc.perform(
        post("/orders/validate").header("Authorization", memberToken())
            .contentType(MediaType.APPLICATION_JSON).content("""{"storeId": ${store.id}, "items": [$items]}"""),
    )

    @Test
    fun `금액이 Int를 넘는 수량은 400으로 거절하고 주문을 만들지 않는다`() {
        // 4,500원 메뉴 477,219개는 Int 곱셈에서 음수가 되고, 음수를 0으로 바꾸는 계산 때문에 0원 주문이 됐다.
        val latte = menuRepository.save(Menu(category = menu.category, name = "라떼", price = 4500))
        val key = "overflow-${System.nanoTime()}"

        createOrder(key, items = itemJson(latte.id, 477_219))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))

        assertThat(orderRepository.findByIdempotencyKey(key)).isNull()
    }

    @Test
    fun `한 항목 수량은 99개까지 받고 100개부터 주문과 사전 검증 모두 400이다`() {
        val key = "quantity-limit-${System.nanoTime()}"

        createOrder("$key-99", items = itemJson(quantity = 99))
            .andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(396_000))
        validateOrder(itemJson(quantity = 99)).andExpect(status().isOk).andExpect(jsonPath("$.isValid").value(true))

        createOrder("$key-100", items = itemJson(quantity = 100)).andExpect(status().isBadRequest)
        validateOrder(itemJson(quantity = 100)).andExpect(status().isBadRequest)
    }

    @Test
    fun `한 주문의 항목은 50개까지 받고 51개부터 주문과 사전 검증 모두 400이다`() {
        val key = "items-limit-${System.nanoTime()}"
        fun lines(count: Int) = List(count) { itemJson(quantity = 1) }.joinToString(",")

        createOrder("$key-50", items = lines(50))
            .andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(200_000))
        validateOrder(lines(50)).andExpect(status().isOk)

        createOrder("$key-51", items = lines(51)).andExpect(status().isBadRequest)
        validateOrder(lines(51)).andExpect(status().isBadRequest)
    }

    @Test
    fun `수량 상한 안이어도 금액이 Int를 넘으면 400이고 쿠폰을 쓰지 않는다`() {
        val pricey = menuRepository.save(Menu(category = menu.category, name = "고가 메뉴", price = 1_500_000_000))
        val coupon = couponRepository.save(
            Coupon(memberId = memberId, name = "1,000원", discountAmount = 1000, expiresAt = LocalDateTime.now().plusDays(1)),
        )
        val key = "amount-limit-${System.nanoTime()}"

        // 한 항목이 넘는 경우와, 항목은 각각 괜찮은데 합계가 넘는 경우
        listOf(itemJson(pricey.id, 2), "${itemJson(pricey.id, 1)}, ${itemJson(pricey.id, 1)}").forEach { items ->
            createOrder(key, couponId = coupon.id, items = items)
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ORDER_AMOUNT_OUT_OF_RANGE"))
            validateOrder(items)
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("ORDER_AMOUNT_OUT_OF_RANGE"))
        }

        assertThat(orderRepository.findByIdempotencyKey(key)).isNull()
        assertThat(couponRepository.findById(coupon.id).get().usedAt).isNull()
    }

    private fun pay(orderId: Long, amount: Int, key: String = "pk-${System.nanoTime()}", token: String = memberToken()) =
        mockMvc.perform(
            post("/payments/confirm").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("""{"orderId": $orderId, "paymentKey": "$key", "amount": $amount}"""),
        )

    private fun storeQueue(query: String = "") =
        mockMvc.perform(get("/orders/store/${store.id}$query").header("Authorization", storeToken())).andExpect(status().isOk)

    @Test
    fun `결제하지 않은 주문은 매장 큐에 없고 매장이 접수하거나 취소할 수 없으며, 결제하면 보인다`() {
        val key = "unpaid-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)
        val orderId = createdOrderId(key)

        storeQueue().andExpect(jsonPath("$.result.length()").value(0))
        storeQueue("?status=PAYMENT_PENDING").andExpect(jsonPath("$.result.length()").value(0))
        mockMvc.perform(get("/orders/$orderId").header("Authorization", storeToken())).andExpect(status().isForbidden)
        listOf(OrderStatus.PENDING, OrderStatus.ACCEPTED, OrderStatus.CANCELLED).forEach {
            changeStatus(orderId, it).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ORDER_NOT_PAID"))
        }

        pay(orderId, 8000).andExpect(status().isCreated)

        storeQueue().andExpect(jsonPath("$.result.length()").value(1)).andExpect(jsonPath("$.result[0].status").value("PENDING"))
        changeStatus(orderId, OrderStatus.ACCEPTED).andExpect(status().isOk)
    }

    private fun cancel(orderId: Long, token: String = memberToken()) =
        mockMvc.perform(post("/orders/$orderId/cancel").header("Authorization", token))

    private fun newCoupon(discount: Int = 1000) = couponRepository.save(
        Coupon(memberId = memberId, name = "할인", discountAmount = discount, expiresAt = LocalDateTime.now().plusDays(1)),
    )

    private fun isCouponUsed(coupon: Coupon) = couponRepository.findById(coupon.id).get().isUsed

    @Test
    fun `결제 기한은 만든 때부터 10분이고, 그 전에는 만료되지 않고 지나면 쿠폰을 돌려준다`() {
        val coupon = newCoupon()
        val key = "expiry-${System.nanoTime()}"
        createOrder(key, couponId = coupon.id).andExpect(status().isCreated)
        val order = orderRepository.findByIdempotencyKey(key)!!
        val expiresAt = order.paymentExpiresAt!!
        assertThat(expiresAt).isBetween(order.createdAt.plusMinutes(9), order.createdAt.plusMinutes(11))

        expiryScheduler.expireOverdue(now = expiresAt.minusSeconds(1))
        assertThat(orderRepository.findById(order.id).get().status).isEqualTo(OrderStatus.PAYMENT_PENDING)
        assertThat(isCouponUsed(coupon)).isTrue()

        expiryScheduler.expireOverdue(now = expiresAt)
        assertThat(orderRepository.findById(order.id).get().status).isEqualTo(OrderStatus.EXPIRED)
        assertThat(isCouponUsed(coupon)).isFalse()
        storeQueue().andExpect(jsonPath("$.result.length()").value(0))
    }

    @Test
    fun `만료된 주문을 결제하면 409 ORDER_EXPIRED이고, 같은 키 재시도는 만료된 주문을, 새 키는 새 주문을 준다`() {
        val coupon = newCoupon()
        val key = "expired-pay-${System.nanoTime()}"
        createOrder(key, couponId = coupon.id).andExpect(status().isCreated)
        val orderId = createdOrderId(key)
        expiryScheduler.expireOverdue(now = LocalDateTime.now().plusMinutes(11))

        createOrder(key, couponId = coupon.id).andExpect(status().isCreated).andExpect(jsonPath("$.orderId").value("$orderId"))
        pay(orderId, 7000).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ORDER_EXPIRED"))
        assertThat(paymentRepository.findByOrderId(orderId)).isNull()

        createOrder("$key-2", couponId = coupon.id).andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(7000))
    }

    @Test
    fun `결제된 주문은 기한이 지나도 만료되지 않고, 결제를 다시 보내도 처음 결제를 돌려준다`() {
        val key = "paid-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)
        val orderId = createdOrderId(key)
        pay(orderId, 8000).andExpect(status().isCreated)

        expiryScheduler.expireOverdue(now = LocalDateTime.now().plusDays(1))
        createOrder(key).andExpect(status().isCreated).andExpect(jsonPath("$.orderId").value("$orderId"))
        pay(orderId, 8000).andExpect(status().isCreated)

        assertThat(orderRepository.findById(orderId).get().status).isEqualTo(OrderStatus.PENDING)
        assertThat(paymentRepository.findAll().count { it.order.id == orderId }).isEqualTo(1)
    }

    @Test
    fun `금액이 틀린 결제는 거절하고 주문은 결제 대기로 남아 다시 결제할 수 있다`() {
        val key = "mismatch-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)
        val orderId = createdOrderId(key)

        pay(orderId, 0).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PAYMENT_AMOUNT_MISMATCH"))
        assertThat(orderRepository.findById(orderId).get().status).isEqualTo(OrderStatus.PAYMENT_PENDING)
        pay(orderId, 8000).andExpect(status().isCreated)
    }

    @Test
    fun `0원 주문은 결제 없이 바로 매장에 보이고 만료되지 않으며, 결제 요청이 와도 결제 기록을 만들지 않는다`() {
        val key = "free-${System.nanoTime()}"
        createOrder(key, couponId = newCoupon(discount = 10_000).id)
            .andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(0))
        val orderId = createdOrderId(key)

        storeQueue().andExpect(jsonPath("$.result[0].status").value("PENDING"))
        expiryScheduler.expireOverdue(now = LocalDateTime.now().plusDays(1))
        assertThat(orderRepository.findById(orderId).get().status).isEqualTo(OrderStatus.PENDING)

        repeat(2) { pay(orderId, 0).andExpect(status().isCreated).andExpect(jsonPath("$.orderId").value("$orderId")) }
        assertThat(paymentRepository.findByOrderId(orderId)).isNull()
    }

    @Test
    fun `새 키로 다시 주문할 때 쿠폰을 결제 대기 주문이 쓰고 있으면 그 주문을 알려 주고, 취소하면 다시 쓸 수 있다`() {
        val coupon = newCoupon()
        val key = "held-${System.nanoTime()}"
        createOrder(key, couponId = coupon.id).andExpect(status().isCreated)
        val orderId = createdOrderId(key)

        createOrder("$key-2", couponId = coupon.id).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REWARD_HELD_BY_UNPAID_ORDER"))
            .andExpect(jsonPath("$.details.orderId[0]").value("$orderId"))

        repeat(2) { cancel(orderId).andExpect(status().isOk).andExpect(jsonPath("$.status").value("CANCELLED")) }
        assertThat(isCouponUsed(coupon)).isFalse()
        storeQueue().andExpect(jsonPath("$.result.length()").value(0))
        pay(orderId, 7000).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ORDER_CANCELLED"))

        createOrder("$key-2", couponId = coupon.id).andExpect(status().isCreated)
        // 새 주문이 쿠폰을 쓴 뒤 옛 주문을 다시 취소해도 쿠폰이 풀리지 않는다
        cancel(orderId).andExpect(status().isOk)
        assertThat(isCouponUsed(coupon)).isTrue()
    }

    @Test
    fun `스탬프를 결제 대기 주문이 쓰고 있어도 그 주문을 알려 준다`() {
        val member = memberRepository.save(
            Member(nickname = "스탬프", phoneNumber = "010${System.nanoTime() % 100_000_000}", stampCount = 10),
        )
        val token = memberToken(member.id!!)
        val body = orderBody().replace("\"useStamp\": false", "\"useStamp\": true")
        fun create(key: String) = mockMvc.perform(
            post("/orders").header("Authorization", token).header("X-Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body),
        )
        val key = "stamp-held-${System.nanoTime()}"
        create(key).andExpect(status().isCreated).andExpect(jsonPath("$.totalAmount").value(3500))

        create("$key-2").andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REWARD_HELD_BY_UNPAID_ORDER"))
            .andExpect(jsonPath("$.details.orderId[0]").value("${createdOrderId(key)}"))
    }

    @Test
    fun `결제된 주문은 고객이 취소할 수 없고 매장 토큰은 고객 취소 API를 쓸 수 없다`() {
        val key = "cancel-paid-${System.nanoTime()}"
        createOrder(key).andExpect(status().isCreated)
        val orderId = createdOrderId(key)
        cancel(orderId, token = storeToken()).andExpect(status().isForbidden)
        pay(orderId, 8000).andExpect(status().isCreated)

        cancel(orderId).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ORDER_ALREADY_PLACED"))
        assertThat(orderRepository.findById(orderId).get().status).isEqualTo(OrderStatus.PENDING)
    }

    @Test
    fun `결제 기록이 없는 옛 PENDING 주문은 만료되지 않고 매장에 그대로 보이며 결제와 매장 취소도 된다`() {
        val legacy = orderRepository.save(
            Order(store = store, memberId = memberId, totalPrice = 8000, idempotencyKey = "legacy-${System.nanoTime()}"),
        )

        expiryScheduler.expireOverdue(now = LocalDateTime.now().plusYears(1))

        storeQueue().andExpect(jsonPath("$.result[0].status").value("PENDING"))
        pay(legacy.id, 8000).andExpect(status().isCreated)
        assertThat(orderRepository.findById(legacy.id).get().status).isEqualTo(OrderStatus.PENDING)
        changeStatus(legacy.id, OrderStatus.CANCELLED).andExpect(status().isOk)
    }
}
