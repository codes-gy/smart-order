package com.gy.smartorder.payment

import com.gy.smartorder.order.Order
import com.gy.smartorder.payment.PaymentTransactionType.REFUND
import com.gy.smartorder.payment.PaymentTransactionType.SALE
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.time.LocalDate
import java.time.LocalDateTime

class FakePaymentTransactionsTest {
    private val repository: PaymentRepository = mock(PaymentRepository::class.java)
    private val fake = FakePaymentTransactions(repository)
    private val day = LocalDate.of(2026, 12, 1)

    private fun payment(id: Long, key: String, hour: Int) =
        Payment(id = id, order = mock(Order::class.java), paymentKey = key, amount = 1_000, approvedAt = day.atTime(hour, 0))

    private fun anyTime(): LocalDateTime = any(LocalDateTime::class.java) ?: LocalDateTime.MIN

    @Test
    fun `승인과 환불을 시간순으로 나눠 주고, 접두어로 어긋난 내역을 만든다`() {
        val refunded = payment(2, "b", 9).apply { refundedAt = day.atTime(11, 0) }
        given(repository.findByApprovedAtGreaterThanEqualAndApprovedAtLessThan(anyTime(), anyTime()))
            .willReturn(listOf(payment(1, "fake-amount-a", 10), refunded, payment(3, "fake-missing-c", 8)))
        given(repository.findByRefundedAtGreaterThanEqualAndRefundedAtLessThan(anyTime(), anyTime())).willReturn(listOf(refunded))

        val first = fake.list(day, null, 2)
        val second = fake.list(day, first.last().transactionKey, 2)

        assertThat((first + second).map { Triple(it.paymentKey, it.type, it.amount) })
            .containsExactly(Triple("b", SALE, 1_000), Triple("fake-amount-a", SALE, 1_100), Triple("b", REFUND, 1_000))
        assertThat(second).hasSize(1)
    }
}
