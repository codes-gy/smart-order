package com.gy.smartorder.settlement

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ForbiddenException
import com.gy.smartorder.payment.PaymentTransactionType
import org.springframework.data.domain.Limit
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

data class StoreSettlementResponse(
    val businessDate: LocalDate,
    val saleCount: Long,
    val saleAmount: Long,
    val refundCount: Long,
    val refundAmount: Long,
    val fee: Long,
    val payoutAmount: Long,
)

data class ReconciliationIssueResponse(
    val id: Long,
    val businessDate: LocalDate,
    val type: PaymentTransactionType,
    val reason: IssueReason,
    val paymentKey: String,
    val pgAmount: Int?,
    val ourAmount: Int?,
    val createdAt: LocalDateTime,
)

@RestController
class SettlementController(
    private val settlements: StoreSettlementRepository,
    private val issues: ReconciliationIssueRepository,
) {
    private companion object {
        const val MAX_DAYS = 93L
        const val ISSUE_PAGE_SIZE = 100
    }

    /** 자기 매장의 일 정산. `GET /stores/`로 시작하는 경로는 공개라 매출을 그 아래에 두지 않는다. */
    @GetMapping("/settlements/store/{storeId}")
    fun getStoreSettlements(
        @AuthenticationPrincipal authenticatedStoreId: Long,
        @PathVariable storeId: Long,
        @RequestParam from: LocalDate,
        @RequestParam to: LocalDate,
    ): List<StoreSettlementResponse> {
        if (authenticatedStoreId != storeId) {
            throw ForbiddenException("STORE_ACCESS_DENIED", "본인 매장의 정산만 볼 수 있어요.")
        }
        if (ChronoUnit.DAYS.between(from, to) !in 0 until MAX_DAYS) {
            throw BadRequestException("INVALID_PERIOD", "조회 기간은 1일부터 ${MAX_DAYS}일까지 고를 수 있어요.")
        }
        return settlements.findByStoreIdAndBusinessDateBetweenOrderByBusinessDate(storeId, from, to).map {
            StoreSettlementResponse(it.businessDate, it.saleCount, it.saleAmount, it.refundCount, it.refundAmount, it.fee, it.payoutAmount)
        }
    }

    /** 아직 맞지 않는 거래를 오래된 것부터. 다음 쪽은 마지막 id를 [afterId]로 보낸다. */
    @GetMapping("/admin/reconciliation-issues")
    fun getOpenIssues(@RequestParam(defaultValue = "0") afterId: Long): List<ReconciliationIssueResponse> =
        issues.findByResolvedAtIsNullAndIdGreaterThanOrderById(afterId, Limit.of(ISSUE_PAGE_SIZE)).map {
            ReconciliationIssueResponse(it.id, it.businessDate, it.type, it.reason, it.paymentKey, it.pgAmount, it.ourAmount, it.createdAt)
        }
}
