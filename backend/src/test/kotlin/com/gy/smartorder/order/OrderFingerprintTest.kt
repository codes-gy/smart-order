package com.gy.smartorder.order

import com.gy.smartorder.order.OrderDto.OrderItemCreateRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 같은 멱등성 키로 온 요청이 같은 주문인지 가르는 지문(OrderFingerprint.kt)의 기준을 고정한다. */
class OrderFingerprintTest {

    private val request = OrderDto.OrderCreateRequest(
        storeId = 1L,
        items = listOf(
            OrderItemCreateRequest(menuId = 1L, quantity = 2, optionChoiceIds = listOf(10L, 11L)),
            OrderItemCreateRequest(menuId = 2L, quantity = 1),
        ),
        packagingType = PackagingType.TAKE_OUT,
        couponId = 7L,
        useStamp = false,
        idempotencyKey = "key",
    )

    @Test
    fun `항목 순서와 옵션 순서만 다르면 지문이 같다`() {
        val reordered = request.copy(
            items = listOf(
                OrderItemCreateRequest(menuId = 2L, quantity = 1),
                OrderItemCreateRequest(menuId = 1L, quantity = 2, optionChoiceIds = listOf(11L, 10L)),
            ),
        )

        assertThat(reordered.fingerprint()).isEqualTo(request.fingerprint())
    }

    @Test
    fun `멱등성 키를 헤더로 보내든 바디로 보내든 지문은 같다`() {
        assertThat(request.copy(idempotencyKey = null).fingerprint()).isEqualTo(request.fingerprint())
    }

    @Test
    fun `주문 내용이 하나라도 다르면 지문이 다르다`() {
        fun withFirstItem(item: OrderItemCreateRequest) = request.copy(items = listOf(item) + request.items.drop(1))
        val first = request.items.first()

        val variants = listOf(
            request,
            request.copy(storeId = 2L),
            request.copy(packagingType = PackagingType.DINE_IN),
            request.copy(couponId = null),
            request.copy(couponId = 8L),
            request.copy(useStamp = true),
            request.copy(items = request.items.dropLast(1)),
            withFirstItem(first.copy(menuId = 3L)),
            withFirstItem(first.copy(quantity = 3)),
            withFirstItem(first.copy(optionChoiceIds = listOf(10L))),
            withFirstItem(first.copy(optionChoiceIds = emptyList())),
        )

        assertThat(variants.map { it.fingerprint() }).doesNotHaveDuplicates()
    }

    @Test
    fun `숫자를 이어 붙이면 같아 보이는 주문이나 옵션이 옮겨 간 주문도 구분한다`() {
        fun items(vararg items: OrderItemCreateRequest) = request.copy(items = items.toList()).fingerprint()

        assertThat(items(OrderItemCreateRequest(1L, 12))).isNotEqualTo(items(OrderItemCreateRequest(11L, 2)))
        assertThat(items(OrderItemCreateRequest(1L, 1, listOf(23L)))).isNotEqualTo(items(OrderItemCreateRequest(1L, 1, listOf(2L, 3L))))
        assertThat(items(OrderItemCreateRequest(1L, 1, listOf(10L)), OrderItemCreateRequest(2L, 1)))
            .isNotEqualTo(items(OrderItemCreateRequest(1L, 1), OrderItemCreateRequest(2L, 1, listOf(10L))))
    }
}
