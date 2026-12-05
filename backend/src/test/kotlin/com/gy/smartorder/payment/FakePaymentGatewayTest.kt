package com.gy.smartorder.payment

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FakePaymentGatewayTest {

    private val gateway = FakePaymentGateway()

    @Test
    fun `같은 멱등성 키로 여러 번 요청해도 환불은 한 번만 처리된다`() {
        val request = RefundRequest("pk-1", 4500, "주문 취소", "refund-1")

        repeat(3) { assertThat(gateway.refund(request)).isEqualTo(RefundResult.Success) }

        assertThat(gateway.processedCount).isEqualTo(1)
    }

    @Test
    fun `실패를 흉내 내는 결제 키는 재시도 가능한 실패를 돌려주고 결과를 남기지 않는다`() {
        val request = RefundRequest(FakePaymentGateway.FAIL_PREFIX + "1", 4500, "주문 취소", "refund-2")

        val result = gateway.refund(request)

        assertThat(result).isInstanceOf(RefundResult.Failure::class.java)
        assertThat((result as RefundResult.Failure).retryable).isTrue()
        assertThat(gateway.processedCount).isEqualTo(0)
    }
}
