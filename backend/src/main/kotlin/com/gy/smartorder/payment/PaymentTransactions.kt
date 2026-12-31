package com.gy.smartorder.payment

import java.time.LocalDate

enum class PaymentTransactionType { SALE, REFUND }

/** PG가 기록한 거래 한 건. [amount]는 승인과 환불 모두 양수다. */
data class PgTransaction(
    val transactionKey: String,
    val paymentKey: String,
    val type: PaymentTransactionType,
    val amount: Int,
)

/** PG 거래 내역 조회 경계(docs/adr/0018). 승인과 환불을 요청하는 [PaymentGateway]와 달리 읽기만 한다. */
interface PaymentTransactions {
    /**
     * 한국 시각 [date] 하루의 거래를 시간순으로 [limit]건까지 돌려준다. [after]는 앞서 받은 마지막 거래의 키다.
     * 돌려준 건수가 [limit]보다 적으면 마지막 쪽이다.
     */
    fun list(date: LocalDate, after: String?, limit: Int): List<PgTransaction>
}
