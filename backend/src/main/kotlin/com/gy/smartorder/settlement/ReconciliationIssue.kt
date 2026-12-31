package com.gy.smartorder.settlement

import com.gy.smartorder.payment.PaymentTransactionType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.time.LocalDate
import java.time.LocalDateTime

enum class IssueReason {
    /** PG에는 있는데 우리 결제 기록에 없거나, 환불이 아직 끝나지 않은 것으로 남아 있다. */
    ONLY_IN_PG,

    /** 우리는 승인이나 환불로 기록했는데 그날 PG 내역에 없다. */
    ONLY_IN_OURS,
    AMOUNT_MISMATCH,

    /** 같은 결제의 승인이나 환불이 PG에 두 번 있다. */
    DUPLICATE_IN_PG,

    /** 환불은 맞지만 원래 승인이 정산된 적이 없어 뺄 금액이 없다. */
    SALE_NOT_SETTLED,
}

/**
 * PG 기록과 우리 기록이 맞지 않는 거래. 정산에서 빼 두고, 다음 정산 때 다시 맞춰 보아 맞으면 [resolvedAt]을 채운다.
 * PG에만 있는 거래는 매장과 결제를 모를 수 있어 결제 키만 남긴다.
 */
@Entity
@Table(
    name = "reconciliation_issue",
    indexes = [
        Index(name = "uk_reconciliation_issue_key", columnList = "issue_key", unique = true),
        Index(name = "idx_reconciliation_issue_payment", columnList = "payment_key, type"),
    ],
)
class ReconciliationIssue(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    /** 같은 문제를 두 번 남기지 않기 위한 키. PG 거래가 있으면 `pg:거래키`, 우리 기록만 있으면 `ours:유형:결제키`. */
    @Column(name = "issue_key", nullable = false, length = 230, updatable = false)
    var issueKey: String,

    @Column(name = "business_date", nullable = false, updatable = false)
    var businessDate: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    var type: PaymentTransactionType,

    @Column(name = "payment_key", nullable = false, length = 200, updatable = false)
    var paymentKey: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var reason: IssueReason,

    @Column(name = "pg_transaction_key", length = 200, updatable = false)
    var pgTransactionKey: String? = null,

    @Column(name = "pg_amount", updatable = false)
    var pgAmount: Int? = null,

    @Column(name = "our_amount")
    var ourAmount: Int? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "resolved_at")
    var resolvedAt: LocalDateTime? = null,
)
