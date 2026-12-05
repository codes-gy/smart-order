package com.gy.smartorder.payment

/** PG에 보내는 환불 요청. [idempotencyKey]가 같으면 PG는 한 번만 환불해야 한다(재시도 안전). */
data class RefundRequest(
    val paymentKey: String,
    val amount: Int,
    val reason: String,
    val idempotencyKey: String,
)

sealed interface RefundResult {
    data object Success : RefundResult

    /** [retryable]이 false면(예: 이미 취소된 결제, 금액 불일치) 다시 보내도 결과가 같아 재시도하지 않는다. */
    data class Failure(val code: String, val message: String, val retryable: Boolean) : RefundResult
}

/**
 * PG(토스페이먼츠 등) 어댑터 경계. 실제 PG 연동은 아직 없고 [FakePaymentGateway]만 있다(docs/adr/0012).
 * 실제 어댑터를 붙일 때 이 인터페이스를 구현하고 `payment.gateway` 설정으로 고르면 된다.
 */
interface PaymentGateway {
    fun refund(request: RefundRequest): RefundResult
}
