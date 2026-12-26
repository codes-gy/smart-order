package com.gy.smartorder.order

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.LocalDateTime

/**
 * 결제 기한이 지난 주문을 주기적으로 만료시킨다(docs/adr/0017). 여러 서버에서 함께 돌아도 된다.
 * 같은 주문을 집어도 [OrderService.expireUnpaidOrder]가 행을 잠그고 상태를 다시 확인해 한 서버만 처리한다.
 */
@Component
class UnpaidOrderExpiryScheduler(
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    @Value("\${order.payment.expiry-enabled:true}") private val enabled: Boolean,
) {
    companion object {
        private val log = LoggerFactory.getLogger(UnpaidOrderExpiryScheduler::class.java)
        private const val BATCH_SIZE = 100
    }

    @Scheduled(fixedDelayString = "\${order.payment.expiry-interval-ms:30000}")
    fun scheduledExpiry() {
        if (enabled) expireOverdue()
    }

    /** 한 번에 [BATCH_SIZE]건까지 주문마다 다른 트랜잭션으로 만료시키고, 이 서버가 만료시킨 건수를 돌려준다. */
    fun expireOverdue(now: LocalDateTime = LocalDateTime.now()): Int {
        val expired = orderRepository.findOverdueUnpaidIds(now, PageRequest.of(0, BATCH_SIZE)).count { orderId ->
            try {
                orderService.expireUnpaidOrder(orderId, now)
            } catch (ex: Exception) {
                // 한 주문의 실패가 나머지를 막지 않게 한다. 상태가 그대로라 다음 주기에 다시 시도한다.
                log.error("결제 기한이 지난 주문 만료 실패 orderId={}", orderId, ex)
                false
            }
        }
        if (expired > 0) log.info("expired unpaid orders count={}", expired)
        return expired
    }
}
