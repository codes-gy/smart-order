package com.gy.smartorder.concurrency

import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.order.CancelReason
import com.gy.smartorder.order.Order
import com.gy.smartorder.order.OrderDto
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.order.OrderService
import com.gy.smartorder.order.OrderStatus
import com.gy.smartorder.order.UnacceptedOrderCancelScheduler
import com.gy.smartorder.payment.Payment
import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.payment.PaymentStatus
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import com.gy.smartorder.support.runConcurrently
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.time.LocalDateTime
import java.time.LocalTime

/** 매장이 주문을 받는 순간 자동 취소가 함께 와도 하나만 이기고, 환불과 스탬프 복원은 취소됐을 때 한 번만 일어나야 한다. */
@SpringBootTest
@ActiveProfiles("test")
class UnacceptedOrderConcurrencyTest @Autowired constructor(
    private val orderService: OrderService,
    private val scheduler: UnacceptedOrderCancelScheduler,
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val storeRepository: StoreRepository,
    private val memberRepository: MemberRepository,
) {
    private val threads = 8

    private val store: Store by lazy {
        storeRepository.save(
            Store(
                name = "수락 경합점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
                businessNumber = "UA-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
                openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
            ),
        )
    }

    /** 스탬프 10개를 쓰고 결제까지 끝났지만 매장이 기한 안에 받지 않은 주문 */
    private inner class Fixture {
        val memberId = memberRepository.save(
            Member(nickname = "수락경합", phoneNumber = "014${System.nanoTime() % 100_000_000}", stampCount = 0),
        ).id!!
        val orderId = orderRepository.save(
            Order(
                store = store, memberId = memberId, totalPrice = 4500, useStamp = true,
                idempotencyKey = "accept-race-${System.nanoTime()}", acceptExpiresAt = LocalDateTime.now().minusMinutes(1),
            ),
        ).also { paymentRepository.save(Payment(order = it, paymentKey = "accept-${System.nanoTime()}", amount = 4500)) }.id

        fun order() = orderRepository.findById(orderId).get()
        fun payment() = paymentRepository.findByOrderId(orderId)!!
        fun stamps() = memberRepository.findById(memberId).get().stampCount
    }

    @RepeatedTest(20)
    fun `매장 수락과 자동 취소가 동시에 오면 하나만 이긴다`() {
        val f = Fixture()

        val results = runConcurrently(threads) { i ->
            if (i % 2 == 0) {
                orderService.updateOrderStatus(f.orderId, OrderDto.OrderStatusUpdateRequest(OrderStatus.ACCEPTED), store.id)
            } else {
                orderService.cancelUnacceptedOrder(f.orderId, LocalDateTime.now())
            }
        }

        val cancelled = results.count { it.getOrNull() == true }
        if (f.order().status == OrderStatus.ACCEPTED) {
            assertThat(cancelled).isZero()
            assertThat(f.payment().status).isEqualTo(PaymentStatus.APPROVED)
            assertThat(f.stamps()).isZero()
        } else {
            assertThat(f.order().status).isEqualTo(OrderStatus.CANCELLED)
            assertThat(f.order().cancelReason).isEqualTo(CancelReason.NOT_ACCEPTED)
            assertThat(cancelled).isEqualTo(1)
            assertThat(f.payment().status).isEqualTo(PaymentStatus.REFUNDED)
            assertThat(f.payment().refundAttempts).isEqualTo(1)
            assertThat(f.stamps()).isEqualTo(10)
        }
    }

    @Test
    fun `여러 서버의 스케줄러가 함께 돌아도 주문마다 한 번만 취소되고 환불된다`() {
        val fixtures = List(5) { Fixture() }

        val counts = runConcurrently(threads) { scheduler.cancelOverdue() }.map { it.getOrThrow() }

        assertThat(counts.sum()).isEqualTo(fixtures.size)
        fixtures.forEach {
            assertThat(it.order().status).isEqualTo(OrderStatus.CANCELLED)
            assertThat(it.payment().refundAttempts).isEqualTo(1)
            assertThat(it.stamps()).isEqualTo(10)
        }
    }
}
