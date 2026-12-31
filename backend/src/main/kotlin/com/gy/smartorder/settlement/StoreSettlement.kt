package com.gy.smartorder.settlement

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate
import java.time.LocalDateTime

/** 매장 하나의 하루 정산. 하루를 마감할 때 [SettlementItem]을 더해 한 번만 만들고 바꾸지 않는다. */
@Entity
@Table(
    name = "store_settlement",
    uniqueConstraints = [UniqueConstraint(name = "uk_store_settlement", columnNames = ["store_id", "business_date"])],
)
class StoreSettlement(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    @Column(name = "store_id", nullable = false, updatable = false)
    var storeId: Long,

    @Column(name = "business_date", nullable = false, updatable = false)
    var businessDate: LocalDate,

    @Column(name = "sale_count", nullable = false, updatable = false)
    var saleCount: Long,

    @Column(name = "sale_amount", nullable = false, updatable = false)
    var saleAmount: Long,

    @Column(name = "refund_count", nullable = false, updatable = false)
    var refundCount: Long,

    /** 환불 금액의 합(양수). */
    @Column(name = "refund_amount", nullable = false, updatable = false)
    var refundAmount: Long,

    @Column(nullable = false, updatable = false)
    var fee: Long,

    /** 매장에 줄 금액 = 승인 - 환불 - 수수료. 환불이 더 많은 날은 음수다. */
    @Column(name = "payout_amount", nullable = false, updatable = false)
    var payoutAmount: Long,
)

/** 정산하는 하루. 이 행을 잠그고 정산 내역을 쓰거나 마감해서, 배치가 겹쳐도 한 줄로 선다. */
@Entity
@Table(name = "settlement_day")
class SettlementDay(
    @Id
    @Column(name = "business_date")
    var businessDate: LocalDate,

    @Column(name = "closed_at")
    var closedAt: LocalDateTime? = null,
)
