package com.gy.smartorder.payment

import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.ForbiddenException
import com.gy.smartorder.common.exception.NotFoundException
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.order.OrderStatus
import com.gy.smartorder.order.OrderStatusChangedEvent
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.LocalDateTime

@Service
@Transactional(readOnly = true)
class PaymentService(
    private val paymentRepository: PaymentRepository,
    private val orderRepository: OrderRepository,
    private val applicationEventPublisher: ApplicationEventPublisher,
    /** 매장이 주문을 받아야 하는 시간(docs/adr/0019). */
    @Value("\${order.accept.expires-in:5m}") private val acceptWindow: Duration,
) {

    @Transactional
    fun confirmPayment(req: PaymentDto.PaymentConfirmRequest, memberId: Long): PaymentDto.PaymentConfirmResponse {
        val paymentKey = req.paymentKey!!

        // 같은 결제 키로 이미 승인 처리된 결제가 있으면 새로 만들지 않고 그대로 재반환한다 (클라이언트 재시도 대응).
        // 단, 소유자가 아니면(=남의 paymentKey를 추측해 조회) 존재 자체를 숨기고 404로 응답한다.
        paymentRepository.findByPaymentKey(paymentKey)?.let { existing ->
            if (existing.order.memberId != memberId) {
                throw NotFoundException("ORDER_NOT_FOUND", "해당 주문을 찾을 수 없습니다.")
            }
            return PaymentDto.PaymentConfirmResponse.from(existing)
        }

        val orderId = req.orderId!!
        // 주문 상태 변경(취소)과 같은 행 잠금으로 줄을 세운다. 잠그지 않으면 취소와 동시에 승인된 결제가 환불 예약을 놓친다.
        val order = orderRepository.findByIdForUpdate(orderId)
            ?: throw NotFoundException("ORDER_NOT_FOUND", "해당 주문을 찾을 수 없습니다. id=$orderId")

        // IDOR 방지(2026-09 보안 점검): orderId만 안다고 아무나 그 주문을 "결제완료" 처리할 수 없도록,
        // 반드시 그 주문을 생성한 본인만 결제를 승인할 수 있게 한다.
        if (order.memberId != memberId) {
            throw ForbiddenException("ORDER_ACCESS_DENIED", "본인 주문만 결제할 수 있습니다.")
        }

        // 취소된 주문은 결제를 받지 않는다(받으면 환불할 경로가 없다).
        if (order.status == OrderStatus.CANCELLED) {
            throw ConflictException("ORDER_CANCELLED", "취소된 주문은 결제할 수 없어요.")
        }

        // 만료와 결제 승인은 같은 행 잠금으로 줄을 선다. 기한이 지났어도 아직 만료 처리 전이면 결제를 받는다(docs/adr/0017).
        if (order.status == OrderStatus.EXPIRED) {
            throw ConflictException("ORDER_EXPIRED", "결제 시간이 지나 주문이 취소됐어요. 사용한 쿠폰과 스탬프는 돌려드렸으니 다시 주문해 주세요.")
        }

        // 같은 주문에 대해 다른 paymentKey로 이미 승인된 결제가 있으면(예: 응답 유실 후 재시도) 기존 결제를 반환한다.
        paymentRepository.findByOrderId(orderId)?.let { existing ->
            return PaymentDto.PaymentConfirmResponse.from(existing)
        }

        val amount = req.amount!!
        if (amount != order.totalPrice) {
            throw ConflictException(
                code = "PAYMENT_AMOUNT_MISMATCH",
                message = "결제 금액이 주문 금액과 일치하지 않습니다.",
                details = mapOf(
                    "expected" to listOf(order.totalPrice.toString()),
                    "actual" to listOf(amount.toString()),
                ),
            )
        }

        // 0원 주문은 만들 때 이미 매장에 접수됐고 PG에 승인이나 환불을 요청할 것이 없어 결제 기록을 남기지 않는다.
        if (amount == 0) {
            return PaymentDto.PaymentConfirmResponse(orderId = order.id.toString(), approvedAt = order.createdAt)
        }

        val payment = Payment(
            order = order,
            paymentKey = paymentKey,
            amount = amount,
        )

        val savedPayment = try {
            paymentRepository.save(payment)
        } catch (ex: DataIntegrityViolationException) {
            // 동시에 같은 주문/결제 키로 요청이 들어온 경쟁 상태: 새로 만들지 않고 기존 결제를 찾아 반환한다.
            paymentRepository.findByPaymentKey(paymentKey)
                ?: paymentRepository.findByOrderId(orderId)
                ?: throw ex
        }

        // 결제가 승인되면 매장에 보인다. 결제 대기 상태가 생기기 전의 PENDING 주문은 이미 보이므로 그대로 둔다.
        if (order.status == OrderStatus.PAYMENT_PENDING) {
            order.placeToStore(acceptUntil = LocalDateTime.now().plus(acceptWindow))
            orderRepository.flush()
            applicationEventPublisher.publishEvent(OrderStatusChangedEvent.of(order))
        }

        return PaymentDto.PaymentConfirmResponse.from(savedPayment)
    }
}
