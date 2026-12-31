package com.gy.smartorder.payment

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 네트워크를 쓰지 않는 가짜 PG 거래 내역(로컬과 데모용). 우리 결제 기록으로 내역을 만들기 때문에 원래는 늘 맞는다.
 * 어긋난 상황을 손으로 확인하려면 결제 키를 [MISSING_PREFIX](PG에 없음)나 [AMOUNT_PREFIX](금액이 100원 많음)로 시작하게 보낸다.
 */
@Component
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "fake", matchIfMissing = true)
class FakePaymentTransactions(private val paymentRepository: PaymentRepository) : PaymentTransactions {

    companion object {
        const val MISSING_PREFIX = "fake-missing-"
        const val AMOUNT_PREFIX = "fake-amount-"
        private val KST = ZoneId.of("Asia/Seoul")
    }

    override fun list(date: LocalDate, after: String?, limit: Int): List<PgTransaction> {
        val (from, to) = serverTime(date) to serverTime(date.plusDays(1))
        val sales = paymentRepository.findByApprovedAtGreaterThanEqualAndApprovedAtLessThan(from, to)
            .map { it.approvedAt to transaction(it, PaymentTransactionType.SALE) }
        val refunds = paymentRepository.findByRefundedAtGreaterThanEqualAndRefundedAtLessThan(from, to)
            .map { it.refundedAt!! to transaction(it, PaymentTransactionType.REFUND) }
        val all = (sales + refunds).filterNot { (_, tx) -> tx.paymentKey.startsWith(MISSING_PREFIX) }
            .sortedWith(compareBy({ it.first }, { it.second.transactionKey })).map { it.second }
        return all.drop(if (after == null) 0 else all.indexOfFirst { it.transactionKey == after } + 1).take(limit)
    }

    private fun transaction(payment: Payment, type: PaymentTransactionType) = PgTransaction(
        transactionKey = "fake-$type-${payment.id}",
        paymentKey = payment.paymentKey,
        type = type,
        amount = payment.amount + if (payment.paymentKey.startsWith(AMOUNT_PREFIX)) 100 else 0,
    )

    private fun serverTime(date: LocalDate): LocalDateTime =
        date.atStartOfDay(KST).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
}
