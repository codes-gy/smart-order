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
            orderService.findByIdempotencyKey(idempotencyKey, memberId, req.fingerprint()) ?: throw ex
        }
    }
}
