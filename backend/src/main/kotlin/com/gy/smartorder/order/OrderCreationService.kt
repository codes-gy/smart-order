package com.gy.smartorder.order

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

/**
 * 주문 생성의 멱등성(X-Idempotency-Key)을 트랜잭션 **밖에서** 마무리한다.
 *
 * 같은 키로 동시에 들어온 요청은 하나만 주문을 만들고, 나머지는 쿠폰/스탬프 조건부 UPDATE(409) 또는
 * 주문 유니크 제약(DataIntegrityViolationException)으로 실패하며 각자의 트랜잭션이 롤백된다.
 * 실패한 트랜잭션 안에서 다시 조회하면 Hibernate 세션이 깨져 500이 나므로(통합 테스트에서 8건 중 5건),
 * 롤백이 끝난 뒤 새 읽기로 먼저 만들어진 주문을 찾아 그대로 돌려준다.
 * 같은 키의 주문이 없으면 진짜로 쿠폰/스탬프가 없는 것인데, 본인의 결제 대기 주문이 쓰고 있다면 그 주문 번호를 알려 준다.
 * 먼저 만들어진 주문과 요청 내용이 다르면 돌려주지 않고 409 `IDEMPOTENCY_KEY_REUSED`가 난다(docs/adr/0015).
 */
@Service
class OrderCreationService(
    private val orderService: OrderService,
) {
    companion object {
        private val RACE_CONFLICT_CODES = setOf("COUPON_ALREADY_USED", "STAMP_NOT_ENOUGH")
    }

    fun createOrder(
        req: OrderDto.OrderCreateRequest,
        idempotencyKeyHeader: String?,
        memberId: Long,
    ): OrderDto.OrderCreateResponse {
        val idempotencyKey = idempotencyKeyHeader?.takeIf { it.isNotBlank() }
            ?: req.idempotencyKey?.takeIf { it.isNotBlank() }
            ?: throw BadRequestException(
                "IDEMPOTENCY_KEY_REQUIRED",
                "멱등성 키(X-Idempotency-Key)가 필요합니다.",
            )

        return try {
            orderService.createOrder(req, idempotencyKey, memberId)
        } catch (ex: DataIntegrityViolationException) {
            orderService.findByIdempotencyKey(idempotencyKey, memberId, req.fingerprint()) ?: throw ex
        } catch (ex: ConflictException) {
            if (ex.code !in RACE_CONFLICT_CODES) throw ex
            orderService.findByIdempotencyKey(idempotencyKey, memberId, req.fingerprint())
                ?: throw rewardConflict(req, memberId, ex)
        }
    }

    /** 결제 화면을 새로고침하면 키가 바뀌어, 앞서 만든 결제 대기 주문이 쿠폰을 쥔 채 새 주문이 거절된다(docs/adr/0017). */
    private fun rewardConflict(req: OrderDto.OrderCreateRequest, memberId: Long, original: ConflictException): ConflictException {
        val orderId = orderService.findUnpaidOrderHoldingRewards(memberId, req.couponId, req.useStamp) ?: return original
        return ConflictException(
            "REWARD_HELD_BY_UNPAID_ORDER",
            "결제를 마치지 않은 주문에서 이 쿠폰이나 스탬프를 쓰고 있어요. 그 주문을 이어서 결제하거나 취소해 주세요.",
            mapOf("orderId" to listOf(orderId)),
        )
    }
}
