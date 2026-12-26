package com.gy.smartorder.concurrency

import com.gy.smartorder.coupon.Coupon
import com.gy.smartorder.coupon.CouponRepository
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.order.Order
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.order.OrderService
import com.gy.smartorder.order.OrderStatus
import com.gy.smartorder.order.UnpaidOrderExpiryScheduler
import com.gy.smartorder.payment.PaymentDto
import com.gy.smartorder.payment.PaymentRepository
import com.gy.smartorder.payment.PaymentService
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

/**
 * 결제 기한이 지난 주문에 만료(여러 서버의 스케줄러), 결제 승인, 고객 취소가 동시에 와도 하나만 이기고
 * 쿠폰과 스탬프는 정확히 한 번만 돌아와야 한다(docs/adr/0017). 환경변수로 PostgreSQL에서도 돌린다.
 */
@SpringBootTest
@ActiveProfiles("test")
class UnpaidOrderConcurrencyTest @Autowired constructor(
    private val orderService: OrderService,
    private val paymentService: PaymentService,
    private val expiryScheduler: UnpaidOrderExpiryScheduler,
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val storeRepository: StoreRepository,
    private val memberRepository: MemberRepository,
    private val couponRepository: CouponRepository,
) {
    private val threads = 9

    /** 쿠폰 1장과 스탬프 10개를 써서 만든(사용 뒤 0개) 결제 대기 주문. 기한은 이미 지났다. */
    private inner class Fixture {
        val memberId = memberRepository.save(
            Member(nickname = "만료경합", phoneNumber = "012${System.nanoTime() % 100_000_000}", stampCount = 0),
        ).id!!
        val couponId = couponRepository.save(
            Coupon(
                memberId = memberId, name = "할인", discountAmount = 1000,
                expiresAt = LocalDateTime.now().plusDays(1), usedAt = LocalDateTime.now(),
            ),
        ).id
        val orderId = orderRepository.save(
            Order(
                store = store, memberId = memberId, totalPrice = 4500, status = OrderStatus.PAYMENT_PENDING,
                couponId = couponId, useStamp = true, idempotencyKey = "unpaid-race-${System.nanoTime()}",
                paymentExpiresAt = LocalDateTime.now().minusMinutes(1),
            ),
        ).id

        fun pay() = paymentService.confirmPayment(
            PaymentDto.PaymentConfirmRequest(orderId, "race-${System.nanoTime()}", 4500), memberId,
        )

        fun status() = orderRepository.findById(orderId).get().status
        fun stamps() = memberRepository.findById(memberId).get().stampCount
        fun couponUsed() = couponRepository.findById(couponId).get().isUsed
        fun payments() = paymentRepository.findAll().count { it.order.id == orderId }
    }

    private val store: Store by lazy {
        storeRepository.save(
            Store(
                name = "만료 경합점", address = "서울시 강남구", phone = "02-0000-0000", status = StoreStatus.OPEN,
                businessNumber = "UO-${System.nanoTime()}", latitude = 37.5, longitude = 127.0,
                openTime = LocalTime.of(9, 0), closeTime = LocalTime.of(22, 0),
            ),
        )
    }

    @Test
    fun `여러 서버의 스케줄러가 함께 돌아도 주문마다 한 번만 만료되고 쿠폰과 스탬프도 한 번만 돌아온다`() {
        val fixtures = List(5) { Fixture() }

        val expiredCounts = runConcurrently(threads) { expiryScheduler.expireOverdue() }.map { it.getOrThrow() }

        assertThat(expiredCounts.sum()).isEqualTo(fixtures.size)
        fixtures.forEach {
            assertThat(it.status()).isEqualTo(OrderStatus.EXPIRED)
            assertThat(it.stamps()).isEqualTo(10)
            assertThat(it.couponUsed()).isFalse()
        }
    }

    @RepeatedTest(20)
    fun `만료, 결제 승인, 고객 취소가 동시에 오면 하나만 이긴다`() {
        val f = Fixture()

        val results = runConcurrently(threads) { i ->
            when (i % 3) {
                0 -> f.pay()
                1 -> orderService.expireUnpaidOrder(f.orderId, LocalDateTime.now())
                else -> orderService.cancelUnpaidOrder(f.orderId, f.memberId)
            }
        }

        val paid = results.filterIndexed { i, r -> i % 3 == 0 && r.isSuccess }.size
        if (f.status() == OrderStatus.PENDING) {
            // 결제가 이겼다. 결제 기록은 하나이고 쿠폰과 스탬프는 쓴 그대로다.
            assertThat(paid).isEqualTo(3)
            assertThat(f.payments()).isEqualTo(1)
            assertThat(f.stamps()).isEqualTo(0)
            assertThat(f.couponUsed()).isTrue()
        } else {
            assertThat(f.status()).isIn(OrderStatus.EXPIRED, OrderStatus.CANCELLED)
            assertThat(paid).isEqualTo(0)
            assertThat(f.payments()).isEqualTo(0)
            assertThat(f.stamps()).isEqualTo(10)
            assertThat(f.couponUsed()).isFalse()
        }
    }
}
