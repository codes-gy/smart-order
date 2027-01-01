package com.gy.smartorder.order

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.connection.MessageListener
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.listener.ChannelTopic
import org.springframework.data.redis.listener.RedisMessageListenerContainer
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime

/**
 * 채널로 오가는 메시지. [OrderDto.OrderTrackingEvent]에 매장 번호만 더한 평평한 모양이라, 배포 중에 매장 번호를 모르는
 * 옛 서버와 섞여도 서로의 메시지를 읽는다(옛 서버는 storeId를 무시하고, 옛 메시지에는 storeId가 없다).
 */
data class OrderEventMessage(
    val orderId: String,
    val status: OrderStatus,
    val updatedAt: LocalDateTime,
    val message: String,
    val storeId: Long? = null,
) {
    fun toChange() = OrderStatusChangedEvent(
        orderId.toLong(), OrderDto.OrderTrackingEvent(orderId, status, updatedAt, message), storeId,
    )

    companion object {
        fun from(change: OrderStatusChangedEvent) = with(change.event) {
            OrderEventMessage(orderId, status, updatedAt, message, change.storeId)
        }
    }
}

/**
 * Redis Pub/Sub으로 주문 상태 이벤트를 모든 인스턴스에 퍼뜨린다.
 * SSE 연결은 그 연결을 받은 서버의 메모리(`OrderEventPublisher`)에만 있으므로, 상태 변경 요청이 다른 서버로
 * 가도 구독자가 이벤트를 받으려면 서버 간 전달이 필요하다. 보낸 서버 자신도 채널에서 받아 내보내므로
 * 전달 경로는 하나뿐이다(로컬 직접 호출 + Redis 수신으로 두 번 나가는 일이 없다).
 * Pub/Sub은 저장하지 않으므로 메시지가 유실되면 클라이언트의 REST 폴링 폴백(GET /orders/{id})이 메운다.
 */
@Configuration
@ConditionalOnProperty(name = ["order.events.relay"], havingValue = "redis", matchIfMissing = true)
class RedisOrderEventRelayConfig {

    companion object {
        const val CHANNEL = "smartorder:order-events"
        private val log = LoggerFactory.getLogger(RedisOrderEventRelayConfig::class.java)
    }

    @Bean
    fun redisOrderEventRelay(redisTemplate: StringRedisTemplate, objectMapper: ObjectMapper): OrderEventRelay =
        object : OrderEventRelay {
            override fun relay(change: OrderStatusChangedEvent) {
                try {
                    redisTemplate.convertAndSend(CHANNEL, objectMapper.writeValueAsString(OrderEventMessage.from(change)))
                } catch (ex: Exception) {
                    // 상태 변경은 이미 커밋됐다. 실시간 알림만 못 간 것이라 클라이언트 폴링 폴백에 맡기고 로그만 남긴다.
                    log.warn("주문 {} 상태 이벤트 Redis 발행 실패: {}", change.orderId, ex.message)
                }
            }
        }

    @Bean
    fun orderEventListenerContainer(
        connectionFactory: RedisConnectionFactory,
        orderEventPublisher: OrderEventPublisher,
        objectMapper: ObjectMapper,
    ): RedisMessageListenerContainer {
        val listener = MessageListener { message, _ ->
            try {
                orderEventPublisher.deliver(objectMapper.readValue(message.body, OrderEventMessage::class.java).toChange())
            } catch (ex: Exception) {
                log.warn("주문 상태 이벤트 수신 처리 실패: {}", ex.message)
            }
        }
        return RedisMessageListenerContainer().apply {
            setConnectionFactory(connectionFactory)
            addMessageListener(listener, ChannelTopic(CHANNEL))
        }
    }
}
