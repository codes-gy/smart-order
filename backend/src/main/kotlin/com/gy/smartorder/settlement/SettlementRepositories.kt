package com.gy.smartorder.settlement

import com.gy.smartorder.payment.PaymentTransactionType
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate

interface SettlementItemRepository : JpaRepository<SettlementItem, Long> {
    fun findByPaymentIdIn(paymentIds: Collection<Long>): List<SettlementItem>
}

interface ReconciliationIssueRepository : JpaRepository<ReconciliationIssue, Long> {
    fun findByIssueKeyIn(issueKeys: Collection<String>): List<ReconciliationIssue>

    /** 아직 맞지 않는 거래를 오래된 것부터. */
    fun findByResolvedAtIsNullAndIdGreaterThanOrderById(afterId: Long, limit: Limit): List<ReconciliationIssue>

    /** 그중 PG 거래를 아는 것. 우리 기록이 고쳐졌으면 다시 맞춰 볼 수 있다. */
    fun findByResolvedAtIsNullAndPgTransactionKeyIsNotNullAndIdGreaterThanOrderById(afterId: Long, limit: Limit): List<ReconciliationIssue>

    fun countByResolvedAtIsNull(): Long
}

interface StoreSettlementRepository : JpaRepository<StoreSettlement, Long> {
    fun findByStoreIdAndBusinessDateBetweenOrderByBusinessDate(storeId: Long, from: LocalDate, to: LocalDate): List<StoreSettlement>

    /** 그날 정산 내역을 매장별로 더해 넣는다. 만든 매장 수를 돌려준다. */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        insert into StoreSettlement (storeId, businessDate, saleCount, saleAmount, refundCount, refundAmount, fee, payoutAmount)
        select i.storeId, i.businessDate,
            sum(case when i.type = :sale then 1L else 0L end), sum(case when i.type = :sale then i.amount else 0L end),
            sum(case when i.type = :sale then 0L else 1L end), sum(case when i.type = :sale then 0L else -i.amount end),
            sum(i.fee), sum(i.amount - i.fee)
        from SettlementItem i where i.businessDate = :date
        group by i.storeId, i.businessDate
        """,
    )
    fun createFromItems(@Param("date") date: LocalDate, @Param("sale") sale: PaymentTransactionType): Int
}

interface SettlementDayRepository : JpaRepository<SettlementDay, LocalDate> {
    @Modifying
    @Query("insert into settlement_day (business_date) values (:date) on conflict do nothing", nativeQuery = true)
    fun createIfAbsent(@Param("date") date: LocalDate): Int

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from SettlementDay d where d.businessDate = :date")
    fun findForUpdate(@Param("date") date: LocalDate): SettlementDay?

    @Query("select max(d.businessDate) from SettlementDay d where d.closedAt is not null")
    fun findLastClosedDate(): LocalDate?
}
