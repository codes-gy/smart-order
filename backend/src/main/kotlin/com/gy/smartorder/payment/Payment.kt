package com.gy.smartorder.payment

import com.gy.smartorder.order.Order
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener
import java.time.LocalDateTime

/**
 * 결제 상태. 승인 뒤 주문이 취소되면 환불을 요청한다(docs/adr/0012).
 * - REFUND_PENDING: 취소 트랜잭션이 환불을 예약함(커밋 뒤 바로 시도)
 * - REFUND_IN_PROGRESS: 한 작업자가 PG에 요청 중(nextRefundAttemptAt까지 다른 작업자가 가져가지 않는 임대)
 * - REFUND_FAILED: 실패. nextRefundAttemptAt이 있으면 그때 재시도, null이면 재시도 중단(수동 확인 필요)
 */
enum class PaymentStatus {
    APPROVED,
    REFUND_PENDING,
    REFUND_IN_PROGRESS,
    REFUNDED,
    REFUND_FAILED,
}

/**
 * 결제 승인 기록. 주문(Order) 1건당 승인된 결제는 1건으로 본다(재결제/부분결제는 범위 밖).
 * 아직 PG(토스페이먼츠 등) 서버 연동 전 단계라, 클라이언트가 PG SDK로 결제를 완료한 뒤
 * 넘겨주는 paymentKey/amount를 서버가 주문 금액과 대조해 저장하는 최소 버전이다.
 * TODO(PG 실연동 시): paymentKey로 PG 결제 승인 API를 서버 side에서 재검증하는 로직 추가 필요.
 */
@Entity
@Table(
    name = "payment",
    indexes = [
        Index(name = "idx_payment_order_id", columnList = "order_id", unique = true),
        Index(name = "idx_payment_payment_key", columnList = "payment_key", unique = true),
        Index(name = "idx_payment_refund_due", columnList = "status, next_refund_attempt_at"),
        Index(name = "idx_payment_approved_at", columnList = "approved_at"),
        Index(name = "idx_payment_refunded_at", columnList = "refunded_at"),
    ]
)
@EntityListeners(AuditingEntityListener::class)
class Payment(

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false, unique = true)
    var order: Order,

    /** PG사가 발급하는 결제 건 식별자. 동일 키로 재요청이 와도 중복 승인되지 않도록 유니크 제약을 건다. */
    @Column(name = "payment_key", nullable = false, unique = true, length = 200)
    var paymentKey: String,

    @Column(nullable = false)
    var amount: Int,

    @CreatedDate
    @Column(name = "approved_at", nullable = false, updatable = false)
    var approvedAt: LocalDateTime = LocalDateTime.now(),

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: PaymentStatus = PaymentStatus.APPROVED,

    /** PG 환불 요청 횟수(성공·실패 모두). */
    @Column(name = "refund_attempts", nullable = false)
    var refundAttempts: Int = 0,

    @Column(name = "last_refund_error", length = 500)
    var lastRefundError: String? = null,

    @Column(name = "refunded_at")
    var refundedAt: LocalDateTime? = null,

    /** 다음 환불 시도 가능 시각. 진행 중이면 임대 만료 시각, 재시도 중단이면 null. */
    @Column(name = "next_refund_attempt_at")
    var nextRefundAttemptAt: LocalDateTime? = null,
)
