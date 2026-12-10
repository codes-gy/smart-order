package com.gy.smartorder.payment

import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.order.Order
import com.gy.smartorder.order.OrderDto
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.order.OrderService
import com.gy.smartorder.order.OrderStatus
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 결제된 주문이 취소되면 PG 어댑터(PaymentGateway)로 환불을 요청하고, 실패하면 상태를 남겨 재시도한다(docs/adr/0012).
 * 실제 PG는 부르지 않는다 — 어댑터를 mock으로 바꿔 성공·실패를 정한다.
 */
@SpringBootTest
@ActiveProfiles("test")
class RefundOnCancelTest @Autowired constructor(
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    private val storeRepository: StoreRepository,
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val refundProcessor: RefundProcessor,
) {
    @MockitoBean
    private lateinit var paymentGateway: PaymentGateway

    private fun anyRequest(): RefundRequest {
        any(RefundRequest::class.java)
        return RefundRequest("", 0, "", "")
    }

    /** captor.capture()는 null을 돌려줘 Kotlin non-null 파라미터에 못 넣으므로 matcher만 등록하고 더미를 돌려준다. */
    private fun capture(captor: ArgumentCaptor<RefundRequest>): RefundRequest {
        captor.capture()
        return RefundRequest("", 0, "", "")
    }

    private fun newPaidOrder(): Pair<Order, Payment> {
        val store = storeRepository.save(
            Store(
                name = "환불점",
                address = "서울시 강남구",
                phone = "02-0000-0000",
                status = StoreStatus.OPEN,
                businessNumber = "RF-${System.nanoTime()}",
                latitude = 37.5,
                longitude = 127.0,
                openTime = LocalTime.of(9, 0),
                closeTime = LocalTime.of(22, 0),
            ),
        )
        val order = orderRepository.save(
            Order(store = store, memberId = 1L, totalPrice = 4500, idempotencyKey = "refund-${System.nanoTime()}"),
        )
        val payment = paymentRepository.save(Payment(order = order, paymentKey = "pk-${System.nanoTime()}", amount = 4500))
        return order to payment
    }

    private fun cancel(order: Order) =
        orderService.updateOrderStatus(order.id, OrderDto.OrderStatusUpdateRequest(OrderStatus.CANCELLED), order.store.id)

    private fun reload(payment: Payment): Payment = paymentRepository.findById(payment.id).get()

    @Test
    fun `결제된 주문을 취소하면 결제 금액 전액을 환불 요청하고 REFUNDED가 된다`() {
        val (order, payment) = newPaidOrder()
        given(paymentGateway.refund(anyRequest())).willReturn(RefundResult.Success)

        cancel(order)

        val captor = ArgumentCaptor.forClass(RefundRequest::class.java)
        verify(paymentGateway).refund(capture(captor))
        assertThat(captor.value.paymentKey).isEqualTo(payment.paymentKey)
        assertThat(captor.value.amount).isEqualTo(4500)
        assertThat(captor.value.idempotencyKey).isEqualTo("refund-${payment.id}")
        val refunded = reload(payment)
        assertThat(refunded.status).isEqualTo(PaymentStatus.REFUNDED)
        assertThat(refunded.refundedAt).isNotNull()
        assertThat(refunded.refundAttempts).isEqualTo(1)
    }

    @Test
    fun `환불이 실패하면 REFUND_FAILED로 남기고, 재시도 때 같은 멱등성 키로 다시 요청해 성공하면 REFUNDED`() {
        val (order, payment) = newPaidOrder()
        given(paymentGateway.refund(anyRequest()))
            .willReturn(RefundResult.Failure("PG_TIMEOUT", "응답 없음", retryable = true))
            .willReturn(RefundResult.Success)

        cancel(order)

        val failed = reload(payment)
        assertThat(failed.status).isEqualTo(PaymentStatus.REFUND_FAILED)
        assertThat(failed.lastRefundError).contains("PG_TIMEOUT")
        assertThat(failed.nextRefundAttemptAt).isAfter(LocalDateTime.now())

        // 재시도 시각이 지났다고 치고 재시도 작업을 돌린다.
        failed.nextRefundAttemptAt = LocalDateTime.now().minusSeconds(1)
        paymentRepository.save(failed)
        refundProcessor.retryDueRefunds()

        val captor = ArgumentCaptor.forClass(RefundRequest::class.java)
        verify(paymentGateway, times(2)).refund(capture(captor))
        assertThat(captor.allValues.map { it.idempotencyKey }.distinct()).containsExactly("refund-${payment.id}")
        val refunded = reload(payment)
        assertThat(refunded.status).isEqualTo(PaymentStatus.REFUNDED)
        assertThat(refunded.refundAttempts).isEqualTo(2)
    }

    @Test
    fun `재시도할 수 없는 실패는 다음 재시도 시각 없이 REFUND_FAILED로 멈춘다`() {
        val (order, payment) = newPaidOrder()
        given(paymentGateway.refund(anyRequest()))
            .willReturn(RefundResult.Failure("ALREADY_CANCELED", "이미 취소된 결제", retryable = false))

        cancel(order)

        val failed = reload(payment)
        assertThat(failed.status).isEqualTo(PaymentStatus.REFUND_FAILED)
        assertThat(failed.nextRefundAttemptAt).isNull()
        refundProcessor.retryDueRefunds()
        verify(paymentGateway, times(1)).refund(anyRequest())
    }

    @Test
    fun `PG 호출이 예외를 던져도 취소는 유지되고 환불은 재시도 대상으로 남는다`() {
        val (order, payment) = newPaidOrder()
        given(paymentGateway.refund(anyRequest())).willThrow(IllegalStateException("connection reset"))

        cancel(order)

        assertThat(orderRepository.findById(order.id).get().status).isEqualTo(OrderStatus.CANCELLED)
        val failed = reload(payment)
        assertThat(failed.status).isEqualTo(PaymentStatus.REFUND_FAILED)
        assertThat(failed.nextRefundAttemptAt).isNotNull()
    }

    @Test
    fun `결제 없는 주문을 취소하면 환불을 요청하지 않는다`() {
        val (order, payment) = newPaidOrder()
        paymentRepository.delete(payment)

        cancel(order)

        verify(paymentGateway, never()).refund(anyRequest())
    }

    @Test
    fun `취소된 주문은 결제 승인할 수 없다`() {
        val (order, payment) = newPaidOrder()
        paymentRepository.delete(payment)
        given(paymentGateway.refund(anyRequest())).willReturn(RefundResult.Success)
        cancel(order)

        assertThatThrownBy {
            paymentService.confirmPayment(PaymentDto.PaymentConfirmRequest(order.id, "pk-after-cancel", 4500), memberId = 1L)
        }.isInstanceOf(ConflictException::class.java)
            .hasFieldOrPropertyWithValue("code", "ORDER_CANCELLED")
    }
}
