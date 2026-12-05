package com.gy.smartorder.order

import org.springframework.context.ApplicationEventPublisher
import com.gy.smartorder.category.Category
import com.gy.smartorder.common.exception.ApiException
import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.coupon.CouponService
import com.gy.smartorder.member.MemberService
import com.gy.smartorder.menu.Menu
import com.gy.smartorder.menu.MenuOptionChoice
import com.gy.smartorder.menu.MenuOptionGroup
import com.gy.smartorder.menu.MenuOptionType
import com.gy.smartorder.menu.MenuRepository
import com.gy.smartorder.menu.MenuStatus
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.LocalTime
import java.util.Optional

/**
 * 주문 생성·사전 검증이 매장 소속, 매장 영업 상태, 숨김 메뉴, 옵션 구조(필수/단일 선택/메뉴 소속)를 확인하는지 본다.
 */
class OrderValidationTest {

    private lateinit var orderRepository: OrderRepository
    private lateinit var storeRepository: StoreRepository
    private lateinit var menuRepository: MenuRepository
    private lateinit var couponService: CouponService
    private lateinit var memberService: MemberService
    private lateinit var orderService: OrderService

    @BeforeEach
    fun setUp() {
        orderRepository = mock(OrderRepository::class.java)
        storeRepository = mock(StoreRepository::class.java)
        menuRepository = mock(MenuRepository::class.java)
        couponService = mock(CouponService::class.java)
        memberService = mock(MemberService::class.java)
        orderService = OrderService(
            orderRepository, storeRepository, menuRepository,
            mock(OrderEventPublisher::class.java), couponService, memberService, mock(ApplicationEventPublisher::class.java),
            mock(com.gy.smartorder.payment.RefundProcessor::class.java),
        )
        given(orderRepository.save(any(Order::class.java))).willAnswer { it.arguments[0] as Order }
    }

    private fun store(id: Long, status: StoreStatus = StoreStatus.OPEN) = Store(
        id = id,
        name = "매장$id",
        address = "서울시 강남구",
        phone = "02-0000-0000",
        status = status,
        businessNumber = "000-00-0000$id",
        latitude = 37.5,
        longitude = 127.0,
        openTime = LocalTime.of(9, 0),
        closeTime = LocalTime.of(22, 0),
    )

    /** 온도(필수·단일: 아이스 101 / 핫 102), 샷 추가(선택·복수: 1샷 201 / 2샷 202) 옵션을 가진 메뉴. */
    private fun menu(store: Store, id: Long = 1L, status: MenuStatus = MenuStatus.ON_SALE): Menu {
        val menu = Menu(id = id, category = Category(id = 1L, store = store, name = "커피"), name = "아메리카노", price = 4000, status = status)
        val temp = MenuOptionGroup(id = 10L, menu = menu, name = "온도", type = MenuOptionType.SINGLE, required = true)
        temp.choices += MenuOptionChoice(id = 101L, optionGroup = temp, label = "아이스", priceDelta = 500)
        temp.choices += MenuOptionChoice(id = 102L, optionGroup = temp, label = "핫")
        val shot = MenuOptionGroup(id = 20L, menu = menu, name = "샷 추가", type = MenuOptionType.MULTIPLE, required = false)
        shot.choices += MenuOptionChoice(id = 201L, optionGroup = shot, label = "1샷", priceDelta = 500)
        shot.choices += MenuOptionChoice(id = 202L, optionGroup = shot, label = "2샷", priceDelta = 1000)
        menu.optionGroups += listOf(temp, shot)
        return menu
    }

    private fun request(storeId: Long = 1L, menuId: Long = 1L, choices: List<Long> = listOf(101L)) = OrderDto.OrderCreateRequest(
        storeId = storeId,
        items = listOf(OrderDto.OrderItemCreateRequest(menuId = menuId, quantity = 1, optionChoiceIds = choices)),
        packagingType = PackagingType.TAKE_OUT,
        idempotencyKey = "idem-validation",
    )

    private fun givenStoreAndMenu(store: Store, menu: Menu) {
        given(storeRepository.findById(store.id)).willReturn(Optional.of(store))
        given(menuRepository.findById(menu.id)).willReturn(Optional.of(menu))
    }

    @Test
    fun `정상 주문은 옵션 가격을 반영해 저장된다`() {
        val store = store(1L)
        givenStoreAndMenu(store, menu(store))

        val res = orderService.createOrder(request(choices = listOf(101L, 201L, 202L)), "idem-validation", memberId = 7L)

        assertThat(res.totalAmount).isEqualTo(4000 + 500 + 500 + 1000)
    }

    @Test
    fun `다른 매장의 메뉴로는 이 매장에 주문할 수 없다`() {
        val store = store(1L)
        val otherStoreMenu = menu(store(2L), id = 9L)
        givenStoreAndMenu(store, otherStoreMenu)

        assertThatThrownBy { orderService.createOrder(request(menuId = 9L), "idem-validation", memberId = 7L) }
            .isInstanceOf(ConflictException::class.java)
            .hasFieldOrPropertyWithValue("code", "ORDER_VALIDATION_FAILED")
        verify(orderRepository, never()).save(any(Order::class.java))
    }

    @Test
    fun `영업 종료나 일시정지 매장에는 주문할 수 없다`() {
        listOf(StoreStatus.CLOSED, StoreStatus.PAUSED).forEach { status ->
            val store = store(1L, status)
            givenStoreAndMenu(store, menu(store))

            assertThatThrownBy { orderService.createOrder(request(), "idem-validation", memberId = 7L) }
                .isInstanceOf(ConflictException::class.java)
                .hasFieldOrPropertyWithValue("code", "STORE_NOT_OPEN")
        }
        verify(orderRepository, never()).save(any(Order::class.java))
    }

    @Test
    fun `숨김 메뉴는 주문할 수 없다`() {
        val store = store(1L)
        givenStoreAndMenu(store, menu(store, status = MenuStatus.HIDDEN))

        assertThatThrownBy { orderService.createOrder(request(), "idem-validation", memberId = 7L) }
            .isInstanceOf(ConflictException::class.java)
            .hasFieldOrPropertyWithValue("code", "ORDER_VALIDATION_FAILED")
        verify(orderRepository, never()).save(any(Order::class.java))
    }

    @Test
    fun `필수 옵션을 고르지 않으면 400이다`() {
        val store = store(1L)
        givenStoreAndMenu(store, menu(store))

        assertThatThrownBy { orderService.createOrder(request(choices = emptyList()), "idem-validation", memberId = 7L) }
            .isInstanceOf(BadRequestException::class.java)
            .hasFieldOrPropertyWithValue("code", "INVALID_OPTIONS")
    }

    @Test
    fun `단일 선택 그룹에서 두 개를 고르면 400이다`() {
        val store = store(1L)
        givenStoreAndMenu(store, menu(store))

        assertThatThrownBy { orderService.createOrder(request(choices = listOf(101L, 102L)), "idem-validation", memberId = 7L) }
            .isInstanceOf(BadRequestException::class.java)
            .hasFieldOrPropertyWithValue("code", "INVALID_OPTIONS")
    }

    @Test
    fun `메뉴에 없는 옵션 id나 같은 옵션 중복은 400이다`() {
        val store = store(1L)
        givenStoreAndMenu(store, menu(store))

        listOf(listOf(101L, 999L), listOf(101L, 201L, 201L)).forEach { choices ->
            assertThatThrownBy { orderService.createOrder(request(choices = choices), "idem-validation", memberId = 7L) }
                .isInstanceOf(BadRequestException::class.java)
                .hasFieldOrPropertyWithValue("code", "INVALID_OPTIONS")
        }
        verify(orderRepository, never()).save(any(Order::class.java))
    }

    @Test
    fun `사전 검증 API도 다른 매장 메뉴와 숨김 메뉴를 문제로 알려 준다`() {
        val store = store(1L)
        given(storeRepository.findById(1L)).willReturn(Optional.of(store))
        given(menuRepository.findById(9L)).willReturn(Optional.of(menu(store(2L), id = 9L)))
        given(menuRepository.findById(5L)).willReturn(Optional.of(menu(store, id = 5L, status = MenuStatus.HIDDEN)))

        val res = orderService.validateOrder(
            OrderDto.OrderValidateRequest(
                storeId = 1L,
                items = listOf(
                    OrderDto.OrderItemCreateRequest(menuId = 9L, quantity = 1, optionChoiceIds = listOf(101L)),
                    OrderDto.OrderItemCreateRequest(menuId = 5L, quantity = 1, optionChoiceIds = listOf(101L)),
                ),
            ),
        )

        assertThat(res.isValid).isFalse()
        assertThat(res.issues.map { it.menuId }).containsExactly("9", "5")
    }

    @Test
    fun `사전 검증 API도 문을 닫은 매장이면 409다`() {
        val store = store(1L, StoreStatus.PAUSED)
        given(storeRepository.findById(1L)).willReturn(Optional.of(store))

        assertThatThrownBy {
            orderService.validateOrder(OrderDto.OrderValidateRequest(storeId = 1L, items = request().items))
        }.isInstanceOf(ApiException::class.java).hasFieldOrPropertyWithValue("code", "STORE_NOT_OPEN")
    }
}
