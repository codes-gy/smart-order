package com.gy.smartorder.order

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.springframework.dao.DataIntegrityViolationException

/** 멱등성 키 경합에서 진 요청이, 롤백 뒤 먼저 만들어진 주문을 돌려받는지 본다(트랜잭션 밖 처리). */
class OrderCreationServiceTest {

    private val orderService = mock(OrderService::class.java)
    private val creationService = OrderCreationService(orderService)

    private val request = OrderDto.OrderCreateRequest(
        storeId = 1L,
        items = listOf(OrderDto.OrderItemCreateRequest(menuId = 1L, quantity = 1)),
        packagingType = PackagingType.TAKE_OUT,
        idempotencyKey = "body-key",
    )
    private val existing = OrderDto.OrderCreateResponse(orderId = "42", totalAmount = 3000)

    @Test
    fun `헤더 키를 바디 키보다 먼저 쓴다`() {
        given(orderService.createOrder(request, "header-key", 1L)).willReturn(existing)

        assertThat(creationService.createOrder(request, "header-key", 1L)).isEqualTo(existing)
    }

    @Test
    fun `헤더와 바디 모두 키가 없으면 400이다`() {
        assertThatThrownBy { creationService.createOrder(request.copy(idempotencyKey = null), " ", 1L) }
            .isInstanceOf(BadRequestException::class.java)
    }

    @Test
    fun `같은 키의 동시 요청이 먼저 주문을 저장해 유니크 제약에 걸리면 그 주문을 돌려준다`() {
        given(orderService.createOrder(request, "body-key", 1L)).willThrow(DataIntegrityViolationException("dup"))
        given(orderService.findByIdempotencyKey("body-key", 1L, request.fingerprint())).willReturn(existing)

        assertThat(creationService.createOrder(request, null, 1L)).isEqualTo(existing)
    }

    @Test
    fun `같은 키의 동시 요청이 먼저 쿠폰이나 스탬프를 써서 409가 나도 그 주문을 돌려준다`() {
        listOf("COUPON_ALREADY_USED", "STAMP_NOT_ENOUGH").forEach { code ->
            reset(orderService)
            given(orderService.createOrder(request, "body-key", 1L)).willThrow(ConflictException(code, "경합"))
            given(orderService.findByIdempotencyKey("body-key", 1L, request.fingerprint())).willReturn(existing)

            assertThat(creationService.createOrder(request, null, 1L)).isEqualTo(existing)
        }
    }

    @Test
    fun `경합에서 졌는데 먼저 만들어진 주문과 내용이 다르면 그 주문을 돌려주지 않고 거절한다`() {
        given(orderService.createOrder(request, "body-key", 1L)).willThrow(DataIntegrityViolationException("dup"))
        given(orderService.findByIdempotencyKey("body-key", 1L, request.fingerprint()))
            .willThrow(ConflictException("IDEMPOTENCY_KEY_REUSED", "다른 내용"))

        assertThatThrownBy { creationService.createOrder(request, null, 1L) }
            .hasFieldOrPropertyWithValue("code", "IDEMPOTENCY_KEY_REUSED")
    }

    @Test
    fun `쿠폰이 진짜로 이미 사용됐고 같은 키의 주문도 없으면 409를 그대로 던진다`() {
        given(orderService.createOrder(request, "body-key", 1L)).willThrow(ConflictException("COUPON_ALREADY_USED", "이미 사용한 쿠폰이에요."))
        given(orderService.findByIdempotencyKey("body-key", 1L, request.fingerprint())).willReturn(null)

        assertThatThrownBy { creationService.createOrder(request, null, 1L) }
            .isInstanceOf(ConflictException::class.java)
            .hasFieldOrPropertyWithValue("code", "COUPON_ALREADY_USED")
    }

    @Test
    fun `경합과 무관한 409(예 STORE_NOT_OPEN)는 재조회 없이 그대로 던진다`() {
        given(orderService.createOrder(request, "body-key", 1L)).willThrow(ConflictException("STORE_NOT_OPEN", "닫힘"))

        assertThatThrownBy { creationService.createOrder(request, null, 1L) }
            .hasFieldOrPropertyWithValue("code", "STORE_NOT_OPEN")
    }
}
