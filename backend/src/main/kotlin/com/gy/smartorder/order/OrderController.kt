package com.gy.smartorder.order

import com.gy.smartorder.config.passport.JwtTokenProvider
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

@RestController
@RequestMapping("/orders")
class OrderController(
    private val orderService: OrderService,
    private val orderCreationService: OrderCreationService,
)
{
    /** 주문 생성 직전 재고/판매상태 재검증 (PRD 3.3, F-03). */
    @PostMapping("/validate")
    fun validateOrder(
        @Valid @RequestBody req: OrderDto.OrderValidateRequest,
    ): ResponseEntity<OrderDto.OrderValidateResponse> {
        val res = orderService.validateOrder(req)
        return ResponseEntity.ok(res)
    }

    /**
     * 주문 생성. 프로젝트 규칙(멱등성 키)에 따라 `X-Idempotency-Key` 헤더를 우선으로 멱등성을
     * 보장하며, 헤더가 없으면 바디의 idempotencyKey로 폴백한다. 둘 다 없으면 400.
     */
    @PostMapping
    fun createOrder(
        @AuthenticationPrincipal memberId: Long,
        @RequestHeader(value = "X-Idempotency-Key", required = false) idempotencyKeyHeader: String?,
        @Valid @RequestBody req: OrderDto.OrderCreateRequest,
    ): ResponseEntity<OrderDto.OrderCreateResponse> {
        val res = orderCreationService.createOrder(req, idempotencyKeyHeader, memberId)
        return ResponseEntity.status(HttpStatus.CREATED).body(res)
    }

    /** 회원 본인의 주문 내역 한 쪽(최신순, F-04). `/orders/{orderId}`보다 구체적인 경로라 먼저 매칭된다. */
    @GetMapping("/me")
    fun getMyOrders(
        @AuthenticationPrincipal memberId: Long,
        @RequestParam(required = false) cursor: Long?,
        @RequestParam(defaultValue = "20") limit: Int,
    ): ResponseEntity<OrderDto.OrderPageResponse> {
        return ResponseEntity.ok(orderService.getMyOrders(memberId, cursor, limit))
    }

    /**
     * 주문 상태 실시간 추적 SSE (프로젝트 지침 4절, PRD 4.1).
     * PING 하트비트는 `OrderEventPublisher`가 15초 주기로 보낸다.
     * 클라이언트는 이 스트림이 끊기면 Exponential Backoff로 재연결하다가 3회 실패 시
     * `GET /orders/{orderId}`(REST Polling)로 폴백한다.
     */
    @GetMapping("/{orderId}/events", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamOrderEvents(
        @PathVariable orderId: Long,
        authentication: Authentication,
    ): SseEmitter {
        return orderService.subscribeToOrderEvents(orderId, authentication.principalId(), authentication.isStoreAdmin())
    }

    /** 본인이 주문한 회원 또는 그 매장의 STORE_ADMIN만 조회 가능 (IDOR 방지 — 2026-09 보안 점검). */
    @GetMapping("/{orderId}")
    fun getOrder(
        @PathVariable orderId: Long,
        authentication: Authentication,
    ): ResponseEntity<OrderDto.OrderResponse> {
        val res = orderService.getOrder(orderId, authentication.principalId(), authentication.isStoreAdmin())
        return ResponseEntity.ok(res)
    }

    /** 매장 관리자 주문 목록 한 쪽(F-05). status는 여러 번 줄 수 있고, 없으면 모든 상태다. STORE_ADMIN 본인 매장만 가능. */
    @GetMapping("/store/{storeId}")
    fun getOrdersByStore(
        @PathVariable storeId: Long,
        @RequestParam(required = false) status: List<OrderStatus>?,
        @RequestParam(required = false) cursor: Long?,
        @RequestParam(defaultValue = "20") limit: Int,
        authentication: Authentication,
    ): ResponseEntity<OrderDto.OrderPageResponse> {
        val res = orderService.getOrdersByStore(storeId, status.orEmpty(), cursor, limit, authentication.principalId())
        return ResponseEntity.ok(res)
    }

    /** 매장 화면용 SSE. 새 주문(PENDING)과 상태 변경을 받는다. 목록은 담지 않으므로 이벤트가 오면 위 목록을 다시 읽는다. */
    @GetMapping("/store/{storeId}/events", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamStoreOrders(
        @PathVariable storeId: Long,
        authentication: Authentication,
    ): SseEmitter = orderService.subscribeToStoreOrders(storeId, authentication.principalId())

    /** 회원이 결제하지 않은 자기 주문을 취소한다. 결제된 주문은 409 (docs/adr/0017). */
    @PostMapping("/{orderId}/cancel")
    fun cancelUnpaidOrder(
        @AuthenticationPrincipal memberId: Long,
        @PathVariable orderId: Long,
    ): ResponseEntity<OrderDto.OrderResponse> {
        return ResponseEntity.ok(orderService.cancelUnpaidOrder(orderId, memberId))
    }

    /** STORE_ADMIN 본인 매장의 주문만 상태 변경 가능 (IDOR 방지 — 2026-09 보안 점검). */
    @PatchMapping("/{orderId}/status")
    fun updateOrderStatus(
        @PathVariable orderId: Long,
        @Valid @RequestBody req: OrderDto.OrderStatusUpdateRequest,
        authentication: Authentication,
    ): ResponseEntity<OrderDto.OrderResponse> {
        val res = orderService.updateOrderStatus(orderId, req, authentication.principalId())
        return ResponseEntity.ok(res)
    }
}

/** Member 토큰이면 memberId, STORE_ADMIN 토큰이면 storeId — AuthController.logout()과 동일한 패턴. */
private fun Authentication.principalId(): Long = principal as Long

private fun Authentication.isStoreAdmin(): Boolean =
    authorities.any { it.authority == "ROLE_${JwtTokenProvider.ROLE_STORE_ADMIN}" }
