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
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate

/**
 * 정산에 반영한 거래 한 줄. PG 기록과 우리 결제 기록이 맞을 때만 만들고, 만든 뒤에는 바꾸지 않는다.
 * 금액과 수수료는 부호가 있다(환불은 음수). 결제 하나의 승인과 환불은 각각 한 번만 반영된다(유니크 제약).
 */
@Entity
@Table(
    name = "settlement_item",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_settlement_item_payment_type", columnNames = ["payment_id", "type"]),
        UniqueConstraint(name = "uk_settlement_item_pg_transaction", columnNames = ["pg_transaction_key"]),
    ],
    indexes = [Index(name = "idx_settlement_item_date_store", columnList = "business_date, store_id")],
)
class SettlementItem(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    @Column(name = "business_date", nullable = false, updatable = false)
    var businessDate: LocalDate,

    @Column(name = "store_id", nullable = false, updatable = false)
    var storeId: Long,

    @Column(name = "payment_id", nullable = false, updatable = false)
    var paymentId: Long,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    var type: PaymentTransactionType,

    @Column(nullable = false, updatable = false)
    var amount: Long,

    @Column(nullable = false, updatable = false)
    var fee: Long,

    @Column(name = "pg_transaction_key", nullable = false, length = 200, updatable = false)
    var pgTransactionKey: String,
)
