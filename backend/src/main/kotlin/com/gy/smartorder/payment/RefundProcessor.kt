package com.gy.smartorder.payment

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.LocalDateTime

/** 취소 트랜잭션이 환불을 예약했다는 이벤트. 커밋 뒤에만 PG를 부르기 위해 쓴다. */
data class RefundRequestedEvent(val paymentId: Long)

/**
 * 주문 취소 시 결제 환불(docs/adr/0012).
 *
 * 1. 취소 트랜잭션 안: 결제를 REFUND_PENDING으로 바꾸고 이벤트만 남긴다(PG 호출 없음 — DB 트랜잭션을 PG 응답에 묶지 않는다).
 * 2. 커밋 직후: 조건부 UPDATE로 작업을 가져가 PG 어댑터에 환불을 요청하고 결과를 새 트랜잭션에 기록한다.
 * 3. 실패: REFUND_FAILED + 다음 시도 시각(지수 백오프). 스케줄러가 시각이 된 건을 다시 가져간다.
 *    재시도할 수 없는 실패이거나 최대 횟수를 넘으면 다음 시각 없이 멈춘다(수동 확인).
 * PG 멱등성 키는 결제마다 고정(`refund-{paymentId}`)이라 재시도해도 PG에서 두 번 환불되지 않는다.
 */
@Component
class RefundProcessor(
    private val paymentRepository: PaymentRepository,
    private val paymentGateway: PaymentGateway,
    private val applicationEventPublisher: ApplicationEventPublisher,
    transactionManager: PlatformTransactionManager,
    @Value("\${payment.refund.max-attempts:5}") private val maxAttempts: Int,
    @Value("\${payment.refund.initial-backoff:1m}") private val initialBackoff: Duration,
    @Value("\${payment.refund.lease:5m}") private val lease: Duration,
    @Value("\${payment.refund.retry-enabled:true}") private val retryEnabled: Boolean,
    meterRegistry: MeterRegistry,
) {
    // 환불 시도 결과: success / failure(PG가 실패 응답) / error(예외 — 응답을 모름). 0이어도 보이게 미리 등록한다.
    private val attemptCounters = listOf("success", "failure", "error").associateWith { result ->
        Counter.builder("smartorder.refund.attempts").tag("result", result)
            .description("PG 환불 요청 결과").register(meterRegistry)
    }

    companion object {
        private val log = LoggerFactory.getLogger(RefundProcessor::class.java)
        private val CLAIMABLE = listOf(PaymentStatus.REFUND_PENDING, PaymentStatus.REFUND_FAILED, PaymentStatus.REFUND_IN_PROGRESS)
        private const val BATCH_SIZE = 50
        private const val MAX_ERROR_LENGTH = 500
    }

    // AFTER_COMMIT 리스너 안에서는 끝난 트랜잭션이 아직 묶여 있어, REQUIRED로 열면 그 트랜잭션에 참여해 커밋되지 않는다.
    private val newTransaction = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    /** 주문 취소 트랜잭션 안에서 부른다. 승인된 결제가 있으면 환불을 예약하고 true. */
    @Transactional
    fun requestRefund(orderId: Long): Boolean {
        val payment = paymentRepository.findByOrderId(orderId) ?: return false
        if (payment.status != PaymentStatus.APPROVED) return false
        payment.status = PaymentStatus.REFUND_PENDING
        payment.nextRefundAttemptAt = LocalDateTime.now()
        applicationEventPublisher.publishEvent(RefundRequestedEvent(payment.id))
        return true
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onRefundRequested(event: RefundRequestedEvent) {
        attempt(event.paymentId)
    }

    @Scheduled(fixedDelayString = "\${payment.refund.retry-interval-ms:60000}")
    fun scheduledRetry() {
        if (retryEnabled) retryDueRefunds()
    }

    /** 다음 시도 시각이 지난 환불을 한 번에 [BATCH_SIZE]건까지 다시 시도한다. */
    fun retryDueRefunds() {
        paymentRepository.findDueRefundIds(CLAIMABLE, LocalDateTime.now(), PageRequest.of(0, BATCH_SIZE))
            .forEach { attempt(it) }
    }

    /** 작업을 가져가면 PG에 환불을 요청하고 결과를 기록한다. 다른 작업자가 이미 가져갔으면 아무것도 안 한다. */
    fun attempt(paymentId: Long) {
        val now = LocalDateTime.now()
        val claimed = newTransaction.execute {
            paymentRepository.claimForRefund(paymentId, CLAIMABLE, PaymentStatus.REFUND_IN_PROGRESS, now, now.plus(lease))
        } == 1
        if (!claimed) return

        val payment = paymentRepository.findById(paymentId).orElse(null) ?: return
        val request = RefundRequest(
            paymentKey = payment.paymentKey,
            amount = payment.amount,
            reason = "주문 취소",
            idempotencyKey = "refund-${payment.id}",
        )
        val result = try {
            paymentGateway.refund(request).also {
                attemptCounters.getValue(if (it is RefundResult.Success) "success" else "failure").increment()
            }
        } catch (ex: Exception) {
            // 네트워크 오류 등 응답을 모르는 실패는 재시도한다. 멱등성 키가 같아 PG에서 두 번 환불되지 않는다.
            attemptCounters.getValue("error").increment()
            RefundResult.Failure("GATEWAY_ERROR", ex.message ?: ex.javaClass.simpleName, retryable = true)
        }
        newTransaction.executeWithoutResult { record(paymentId, result) }
    }

    private fun record(paymentId: Long, result: RefundResult) {
        val payment = paymentRepository.findById(paymentId).orElse(null) ?: return
        when (result) {
            RefundResult.Success -> {
                payment.status = PaymentStatus.REFUNDED
                payment.refundedAt = LocalDateTime.now()
                payment.lastRefundError = null
                payment.nextRefundAttemptAt = null
                log.info("refund succeeded paymentId={} orderId={} attempts={}", payment.id, payment.order.id, payment.refundAttempts)
            }
            is RefundResult.Failure -> {
                val retry = result.retryable && payment.refundAttempts < maxAttempts
                payment.status = PaymentStatus.REFUND_FAILED
                payment.lastRefundError = "${result.code}: ${result.message}".take(MAX_ERROR_LENGTH)
                payment.nextRefundAttemptAt = if (retry) LocalDateTime.now().plus(backoff(payment.refundAttempts)) else null
                log.warn(
                    "refund failed paymentId={} orderId={} attempts={} code={} willRetry={}",
                    payment.id, payment.order.id, payment.refundAttempts, result.code, retry,
                )
            }
        }
    }

    /** 1번째 실패 뒤 initialBackoff, 그다음부터 두 배씩(1분, 2분, 4분, ...). */
    private fun backoff(attempts: Int): Duration = initialBackoff.multipliedBy(1L shl (attempts - 1).coerceIn(0, 10))
}
