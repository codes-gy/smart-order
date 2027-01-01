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
import com.gy.smartorder.payment.PaymentDto
import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.payment.PaymentService
import com.gy.smartorder.payment.PaymentStatus
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import com.gy.smartorder.support.sentOrderEvents
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Date

/** 매장은 새 주문을 바로 알고, 제때 받지 않은 주문은 자동으로 취소되고 환불된다(docs/adr/0019). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StoreOrderAlertTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jwt: JwtTokenProvider,
    private val orderService: OrderService,
    private val paymentService: PaymentService,
    private val publisher: OrderEventPublisher,
    private val scheduler: UnacceptedOrderCancelScheduler,
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val storeRepository: StoreRepository,
    private val categoryRepository: CategoryRepository,
    private val menuRepository: MenuRepository,
    private val memberRepository: MemberRepository,
    private val couponRepository: CouponRepository,
) {
    @MockitoBean
    private lateinit var tokenRevocationStore: TokenRevocationStore

    private lateinit var store: Store
    private lateinit var menu: Menu
    private var memberId = 0L

    @BeforeEach
    fun setUp() {
        given(tokenRevocationStore.check(anyLong(), any(Date::class.java) ?: Date(), any()))
            .willReturn(TokenRevocationStore.Status.VALID)
        store = newStore()
        menu = menuRepository.save(Menu(category = categoryRepository.save(Category(store = store, name = "커피")), name = "아메리카노", price = 4000))
        memberId = memberRepository.save(Member(nickname = "알림", phoneNumber = "013${System.nanoTime() % 100_000_000}")).id!!
    }

    private fun newStore() = storeRepository.save(
        Store(
            name = "알림점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
            businessNumber = "AL-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
            openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
        ),
    )

    private fun newCoupon(discount: Int) = couponRepository.save(
        Coupon(memberId = memberId, name = "할인", discountAmount = discount, expiresAt = LocalDateTime.now().plusDays(1)),
    )

    private fun create(coupon: Coupon? = null): Long = orderService.createOrder(
        OrderDto.OrderCreateRequest(
            storeId = store.id, items = listOf(OrderDto.OrderItemCreateRequest(menu.id, 1)),
            packagingType = PackagingType.TAKE_OUT, couponId = coupon?.id,
        ),
        "alert-${System.nanoTime()}", memberId,
    ).orderId.toLong()

    private fun pay(orderId: Long, amount: Int = 4000) =
        paymentService.confirmPayment(PaymentDto.PaymentConfirmRequest(orderId, "alert-${System.nanoTime()}", amount), memberId)

    private fun change(orderId: Long, status: OrderStatus) =
        orderService.updateOrderStatus(orderId, OrderDto.OrderStatusUpdateRequest(status), store.id)

    private fun order(id: Long) = orderRepository.findById(id).get()
    private fun storeToken(s: Store = store) = "Bearer " + jwt.generateAccessToken(s.id, JwtTokenProvider.ROLE_STORE_ADMIN)
    private fun memberToken() = "Bearer " + jwt.generateAccessToken(memberId, "USER")

    @Test
    fun `결제된 주문과 그 뒤의 상태 변경이 매장 구독으로 온다`() {
        val mine = orderService.subscribeToStoreOrders(store.id, store.id)
        val other = newStore().let { orderService.subscribeToStoreOrders(it.id, it.id) }

        val orderId = create()
        assertThat(mine.sentOrderEvents()).isEmpty() // 아직 결제 전이다
        pay(orderId)
        change(orderId, OrderStatus.ACCEPTED)

        assertThat(mine.sentOrderEvents().map { it.orderId to it.status })
            .containsExactly("$orderId" to OrderStatus.PENDING, "$orderId" to OrderStatus.ACCEPTED)
        assertThat(other.sentOrderEvents()).isEmpty()
    }

    @Test
    fun `0원 주문은 만들자마자 매장에 알린다`() {
        val subscription = orderService.subscribeToStoreOrders(store.id, store.id)

        val orderId = create(newCoupon(10_000))

        assertThat(subscription.sentOrderEvents().map { it.orderId }).containsExactly("$orderId")
    }

    @Test
    fun `결제하지 않고 취소하거나 만료된 주문은 매장에 알리지 않는다`() {
        val subscription = orderService.subscribeToStoreOrders(store.id, store.id)

        orderService.cancelUnpaidOrder(create(), memberId)
        orderService.expireUnpaidOrder(create(), LocalDateTime.now().plusMinutes(11))

        assertThat(subscription.sentOrderEvents()).isEmpty()
    }

    @Test
    fun `매장 구독은 그 매장 계정만 할 수 있다`() {
        val path = "/orders/store/${store.id}/events"
        fun open(token: String?) = mockMvc.perform(
            get(path).accept(MediaType.TEXT_EVENT_STREAM).apply { token?.let { header("Authorization", it) } },
        )

        open(storeToken()).andExpect(status().isOk).andExpect(request().asyncStarted())
        open(storeToken(newStore())).andExpect(status().isForbidden)
        open(memberToken()).andExpect(status().isForbidden)
        open(null).andExpect(status().isUnauthorized)

        assertThat(publisher.storeSubscriberCount(store.id)).isEqualTo(1)
    }

    @Test
    fun `매장이 5분 안에 받지 않은 주문은 취소되고 결제와 쿠폰이 돌아온다`() {
        val coupon = newCoupon(1000)
        val orderId = create(coupon)
        val tracking = orderService.subscribeToOrderEvents(orderId, memberId, isStoreAdmin = false)
        pay(orderId, 3000)
        val deadline = order(orderId).acceptExpiresAt!!
        assertThat(deadline).isCloseTo(LocalDateTime.now().plusMinutes(5), within(30, ChronoUnit.SECONDS))

        scheduler.cancelOverdue(now = deadline.minusSeconds(1))
        assertThat(order(orderId).status).isEqualTo(OrderStatus.PENDING)

        scheduler.cancelOverdue(now = deadline)
        assertThat(order(orderId).status).isEqualTo(OrderStatus.CANCELLED)
        assertThat(order(orderId).cancelReason).isEqualTo(CancelReason.NOT_ACCEPTED)
        assertThat(paymentRepository.findByOrderId(orderId)!!.status).isEqualTo(PaymentStatus.REFUNDED)
        assertThat(couponRepository.findById(coupon.id).get().isUsed).isFalse()
        assertThat(tracking.sentOrderEvents().last().message).contains("매장이 주문을 확인하지 못해")
        mockMvc.perform(get("/orders/$orderId").header("Authorization", memberToken()))
            .andExpect(jsonPath("$.cancelReason").value("NOT_ACCEPTED"))
        mockMvc.perform(get("/orders/me").header("Authorization", memberToken()))
            .andExpect(jsonPath("$.result[0].cancelReason").value("NOT_ACCEPTED"))
    }

    @Test
    fun `매장이 받은 주문과 기한이 없는 옛 주문은 자동으로 취소되지 않는다`() {
        val accepted = create().also { pay(it); change(it, OrderStatus.ACCEPTED) }
        val legacy = orderRepository.save(
            Order(store = store, memberId = memberId, totalPrice = 4000, idempotencyKey = "alert-legacy-${System.nanoTime()}"),
        ).id

        scheduler.cancelOverdue(now = LocalDateTime.now().plusYears(1))

        assertThat(order(accepted).status).isEqualTo(OrderStatus.ACCEPTED)
        assertThat(order(legacy).status).isEqualTo(OrderStatus.PENDING)
    }

    @Test
    fun `취소한 쪽이 이유로 남고, 매장 목록은 접수 대기 주문에만 기한을 보여 준다`() {
        val rejected = create().also { pay(it); change(it, OrderStatus.CANCELLED) }
        val unpaid = create().also { orderService.cancelUnpaidOrder(it, memberId) }
        assertThat(order(rejected).cancelReason).isEqualTo(CancelReason.STORE)
        assertThat(order(unpaid).cancelReason).isEqualTo(CancelReason.CUSTOMER)

        val waiting = create().also { pay(it) }
        val accepted = create().also { pay(it); change(it, OrderStatus.ACCEPTED) }
        val page = orderService.getOrdersByStore(store.id, emptyList(), null, 20, store.id).result.associateBy { it.orderId.toLong() }
        assertThat(page.getValue(waiting).acceptExpiresAt).isNotNull()
        assertThat(page.getValue(accepted).acceptExpiresAt).isNull()
    }
}
