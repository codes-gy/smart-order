package com.gy.smartorder.payment

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * 네트워크를 쓰지 않는 가짜 PG 어댑터(로컬·테스트·데모용). 실제 PG를 부르지 않는다.
 * - 같은 멱등성 키로 다시 오면 처음 결과를 그대로 돌려준다(실제 PG의 멱등 환불 흉내).
 * - 결제 키가 [FAIL_PREFIX]로 시작하면 재시도 가능한 실패를 돌려준다(실패·재시도 경로를 손으로 확인하는 용도).
 * `payment.gateway=fake`(기본)일 때만 등록된다. 다른 값이면 실제 어댑터 빈이 있어야 앱이 뜬다.
 */
@Component
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "fake", matchIfMissing = true)
class FakePaymentGateway : PaymentGateway {

    companion object {
        const val FAIL_PREFIX = "fake-fail-"
        private val log = LoggerFactory.getLogger(FakePaymentGateway::class.java)
    }

    private val results = ConcurrentHashMap<String, RefundResult>()

    /** 지금까지 실제로 "환불 처리"한 횟수(멱등 재요청은 세지 않는다). 테스트 확인용. */
    val processedCount: Int
        get() = results.values.count { it == RefundResult.Success }

    override fun refund(request: RefundRequest): RefundResult =
        results.computeIfAbsent(request.idempotencyKey) {
            val result = if (request.paymentKey.startsWith(FAIL_PREFIX)) {
                RefundResult.Failure("FAKE_PG_UNAVAILABLE", "가짜 PG가 실패를 흉내 냈어요.", retryable = true)
            } else {
                RefundResult.Success
            }
            log.info("[FakePG] refund key={} amount={} result={}", request.idempotencyKey, request.amount, result)
            result
        }.also { result ->
            // 실패는 저장해 두면 재시도가 영원히 실패하므로 지운다 — 실제 PG도 실패한 요청은 다시 받을 수 있다.
            if (result is RefundResult.Failure) results.remove(request.idempotencyKey)
        }
}
