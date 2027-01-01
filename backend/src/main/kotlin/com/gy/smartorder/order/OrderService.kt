package com.gy.smartorder.order

import org.springframework.context.ApplicationEventPublisher
import com.gy.smartorder.payment.RefundProcessor
import com.gy.smartorder.menu.MenuOptionType
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreStatus
import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.ForbiddenException
import com.gy.smartorder.common.exception.NotFoundException
import com.gy.smartorder.menu.Menu
import com.gy.smartorder.menu.MenuStatus
import com.gy.smartorder.menu.MenuRepository
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.coupon.CouponService
import com.gy.smartorder.member.MemberService
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.time.Duration
import java.time.LocalDateTime

@Service
@Transactional(readOnly = true)
class OrderService(
    private val orderRepository: OrderRepository,
    private val storeRepository: StoreRepository,
    private val menuRepository: MenuRepository,
    private val orderEventPublisher: OrderEventPublisher,
    private val couponService: CouponService,
    private val memberService: MemberService,
    private val applicationEventPublisher: ApplicationEventPublisher,
    private val refundProcessor: RefundProcessor,
    /** 주문을 만든 뒤 결제를 기다리는 시간(docs/adr/0017). */
    @Value("\${order.payment.expires-in:10m}") private val paymentWindow: Duration = Duration.ofMinutes(10),
    /** 매장이 주문을 받아야 하는 시간(docs/adr/0019). */
    @Value("\${order.accept.expires-in:5m}") private val acceptWindow: Duration = Duration.ofMinutes(5),
)
{
    /** 주문 생성 직전 재고/판매상태를 서버 기준으로 재검증한다 (PRD 3.3, F-03). */
    fun validateOrder(req: OrderDto.OrderValidateRequest): OrderDto.OrderValidateResponse {
        val store = findOpenStoreOrThrow(req.storeId!!)
        val issues = validateItems(store.id, req.items)
        return OrderDto.OrderValidateResponse(isValid = issues.isEmpty(), issues = issues)
    }

    /**
     * 주문을 한 트랜잭션으로 만든다(쿠폰·스탬프 사용 포함). 같은 멱등성 키의 동시 요청과 경합해 실패하면
     * 예외를 그대로 던지고 트랜잭션은 롤백된다 — 이미 만들어진 주문을 찾아 돌려주는 일은 트랜잭션 밖의
     * [OrderCreationService]가 한다(실패한 트랜잭션·세션 안에서 다시 조회하면 Hibernate 세션이 깨져 500이 난다).
     */
    @Transactional
    fun createOrder(
        req: OrderDto.OrderCreateRequest,
        idempotencyKey: String,
        memberId: Long,
    ): OrderDto.OrderCreateResponse {
        // 같은 키로 이미 만들어진 주문이 있으면 새로 만들지 않고 그대로 재반환한다 (진짜 멱등 동작).
        val fingerprint = req.fingerprint()
        findByIdempotencyKey(idempotencyKey, memberId, fingerprint)?.let { return it }

        val store = findOpenStoreOrThrow(req.storeId!!)

        val issues = validateItems(store.id, req.items)
        if (issues.isNotEmpty()) {
            throw ConflictException(
                code = "ORDER_VALIDATION_FAILED",
                message = "주문 내용이 변경되었어요. 장바구니를 다시 확인해주세요.",
                details = mapOf("issues" to issues.map { it.message }),
            )
        }

        val order = Order(
            store = store,
            memberId = memberId,
            packagingType = req.packagingType!!,
            couponId = req.couponId,
            useStamp = req.useStamp,
            idempotencyKey = idempotencyKey,
            requestFingerprint = fingerprint,
        )

        req.items.forEach { itemReq ->
            val menu = menuRepository.findByIdOrNull(itemReq.menuId!!)
                ?: throw NotFoundException("MENU_NOT_FOUND", "해당 메뉴를 찾을 수 없습니다. id=${itemReq.menuId}")
            val quantity = itemReq.quantity!!
            val unitPrice = unitPrice(menu, itemReq.optionChoiceIds)
            val orderItem = OrderItem(
                menuId = menu.id,
                menuName = menu.name,
                price = unitPrice,
                quantity = quantity,
                totalPrice = toAmount(unitPrice.toLong() * quantity),
                optionChoiceIds = itemReq.optionChoiceIds.toMutableList(),
            )
            order.addOrderItem(orderItem)
        }

        val itemsAmount = order.orderItems.sumOf { it.totalPrice.toLong() }
        // 같은 키의 동시 요청이 먼저 쿠폰/스탬프를 썼다면 여기서 ConflictException, 주문 저장에서
        // 유니크 제약(DataIntegrityViolationException)이 난다. 둘 다 OrderCreationService가 처리한다.
        val couponDiscount = req.couponId?.let { couponService.redeem(memberId, it) } ?: 0
        val stampDiscount = if (req.useStamp) memberService.redeemStamp(memberId) else 0
        // 할인이 더 크면 0원이다. 금액이 넘쳐 음수가 된 값까지 0원으로 바꾸지 않도록 Long으로 계산하고 범위를 확인한다.
        order.totalPrice = toAmount((itemsAmount - couponDiscount - stampDiscount).coerceAtLeast(0))

        // 낼 돈이 있으면 결제가 승인될 때까지 매장에 보이지 않는다. 0원이면 결제할 것이 없어 바로 접수 대기(PENDING)다.
        val now = LocalDateTime.now()
        if (order.totalPrice > 0) order.awaitPayment(until = now.plus(paymentWindow)) else order.placeToStore(acceptUntil = now.plus(acceptWindow))

        val savedOrder = orderRepository.save(order)
        if (savedOrder.isVisibleToStore) publishStatusChanged(savedOrder)

        return OrderDto.OrderCreateResponse(orderId = savedOrder.id.toString(), totalAmount = savedOrder.totalPrice)
    }

    /**
     * 멱등성 키로 이미 만들어진 주문을 찾는다. 키는 전역 유니크라, 다른 회원이 같은 키로 만든 주문이면
     * 그 주문을 돌려주지 않고 409로 막는다(남의 주문 번호·금액 노출 방지).
     * 본인 주문이어도 요청 내용의 지문이 다르면 409로 막는다. 처음 주문을 돌려주면 바뀐 내용으로 주문된 줄 알게 된다.
     */
    fun findByIdempotencyKey(idempotencyKey: String, memberId: Long, fingerprint: String): OrderDto.OrderCreateResponse? {
        val existing = orderRepository.findByIdempotencyKey(idempotencyKey) ?: return null
        if (existing.memberId != memberId) {
            throw ConflictException("IDEMPOTENCY_KEY_CONFLICT", "이미 다른 주문에 쓰인 멱등성 키예요. 새 키로 다시 시도해 주세요.")
        }
        // 지문이 없는 예전 주문은 비교할 수 없으므로 같은 요청으로 본다
        if (existing.requestFingerprint != null && existing.requestFingerprint != fingerprint) {
            throw ConflictException(
                "IDEMPOTENCY_KEY_REUSED",
                "앞서 보낸 주문과 내용이 달라 주문을 새로 만들지 않았어요. 주문 내역을 확인한 뒤 다시 결제해 주세요.",
            )
        }
        return OrderDto.OrderCreateResponse(orderId = existing.id.toString(), totalAmount = existing.totalPrice)
    }

    /** 회원 본인의 주문 내역 한 쪽(최신순, F-04). [cursor]는 앞 쪽의 마지막 주문 번호다. */
    fun getMyOrders(memberId: Long, cursor: Long?, limit: Int): OrderDto.OrderPageResponse =
        readPage(limit) { orderRepository.findMemberPage(memberId, cursor ?: Long.MAX_VALUE, it) }

    /** 다음 쪽이 있는지 알려고 한 건 더 읽는다. */
    private fun readPage(limit: Int, read: (Limit) -> List<Order>): OrderDto.OrderPageResponse {
        val pageSize = limit.coerceIn(1, MAX_ORDER_PAGE_SIZE)
        val orders = read(Limit.of(pageSize + 1))
        val page = orders.take(pageSize)
        val hasNext = orders.size > pageSize
        return OrderDto.OrderPageResponse(
            result = page.map { OrderDto.OrderSummaryResponse.from(it) },
            meta = OrderDto.PageMeta(nextCursor = if (hasNext) page.last().id.toString() else null, hasNext = hasNext),
        )
    }

    /**
     * @param principalId 요청자 식별자 — Member 토큰이면 memberId, STORE_ADMIN 토큰이면 storeId
     *   (JwtAuthenticationFilter가 그렇게 principal을 채운다. AuthController.logout()의 동일 패턴 참고).
     * @param isStoreAdmin true면 order.store.id와, false면 order.memberId와 비교해 소유권을 검증한다.
     */
    fun getOrder(orderId: Long, principalId: Long, isStoreAdmin: Boolean): OrderDto.OrderResponse {
        val order = findOrderOrThrow(orderId)
        assertOrderAccess(order, principalId, isStoreAdmin)
        return OrderDto.OrderResponse.from(order)
    }

    /** 매장 관리자 주문 목록 한 쪽(최신순, F-05). [statuses]가 비면 모든 상태다. 결제되지 않은 주문은 빠진다. */
    fun getOrdersByStore(
        storeId: Long,
        statuses: Collection<OrderStatus>,
        cursor: Long?,
        limit: Int,
        principalStoreId: Long,
    ): OrderDto.OrderPageResponse {
        assertOwnStore(storeId, principalStoreId)
        return readPage(limit) {
            orderRepository.findStorePage(storeId, statuses.ifEmpty { OrderStatus.entries }, cursor ?: Long.MAX_VALUE, it)
        }
    }

    @Transactional
    fun updateOrderStatus(orderId: Long, req: OrderDto.OrderStatusUpdateRequest, principalStoreId: Long): OrderDto.OrderResponse {
        // 잠근 채로 읽는다. 동시에 온 같은 주문의 상태 변경은 앞 트랜잭션이 커밋될 때까지 기다렸다가 바뀐 상태를 보므로
        // 아래 "같은 상태 재요청"이나 전이 규칙에 걸려, 적립·복원 같은 부수 효과가 주문당 한 번만 일어난다.
        val order = orderRepository.findByIdForUpdate(orderId)
            ?: throw NotFoundException("ORDER_NOT_FOUND", "해당 주문을 찾을 수 없습니다. id=$orderId")
        assertOwnStore(order.store.id, principalStoreId)
        if (!order.isVisibleToStore) {
            throw ConflictException("ORDER_NOT_PAID", "결제되지 않은 주문이라 상태를 바꿀 수 없어요.")
        }
        val newStatus = req.status!!
        // 같은 상태로의 재요청(네트워크 재시도 등)은 아무것도 바꾸지 않고 현재 상태를 그대로 돌려준다.
        if (order.status == newStatus) {
            return OrderDto.OrderResponse.from(order)
        }
        if (!order.status.canTransitionTo(newStatus)) {
            throw ConflictException(
                "INVALID_TRANSITION",
                "${order.status} 상태의 주문은 $newStatus 상태로 바꿀 수 없어요.",
            )
        }
        order.updateStatus(newStatus)
        when (newStatus) {
            // 전이 규칙상 PICKED_UP에는 READY에서 한 번만 들어올 수 있어 적립도 주문당 한 번이다.
            OrderStatus.PICKED_UP -> memberService.earnStamp(order.memberId)
            OrderStatus.CANCELLED -> cancelPlaced(order, CancelReason.STORE)
            else -> Unit
        }
        publishStatusChanged(order)
        return OrderDto.OrderResponse.from(order)
    }

    /**
     * 매장이 기한 안에 받지 않은 주문을 취소하고 true를 돌려준다. 그 사이 매장이 받거나 거절했거나 다른 서버가 먼저
     * 취소했으면 false. 매장의 상태 변경과 같은 행 잠금으로 줄을 서므로 둘 중 하나만 상태를 바꾼다(docs/adr/0019).
     */
    @Transactional
    fun cancelUnacceptedOrder(orderId: Long, now: LocalDateTime): Boolean {
        val order = orderRepository.findByIdForUpdate(orderId) ?: return false
        val deadline = order.acceptExpiresAt
        if (order.status != OrderStatus.PENDING || deadline == null || deadline.isAfter(now)) return false
        cancelPlaced(order, CancelReason.NOT_ACCEPTED)
        publishStatusChanged(order)
        return true
    }

    /** 매장에 접수됐던 주문을 취소한다. 결제가 있으면 환불을 예약하고, PG 호출은 커밋된 뒤에 한다(docs/adr/0012). */
    private fun cancelPlaced(order: Order, reason: CancelReason) {
        order.cancel(reason)
        restoreRewards(order)
        refundProcessor.requestRefund(order.id)
    }

    /**
     * 고객이 결제하지 않은 자기 주문을 취소한다. 쿠폰과 스탬프를 바로 돌려받아 다시 주문할 수 있다.
     * 이미 취소됐거나 만료된 주문이면 바꿀 것이 없으므로 현재 상태를 그대로 돌려준다. 결제된 주문은 매장만 취소할 수 있다.
     */
    @Transactional
    fun cancelUnpaidOrder(orderId: Long, memberId: Long): OrderDto.OrderResponse {
        val order = orderRepository.findByIdForUpdate(orderId)
            ?: throw NotFoundException("ORDER_NOT_FOUND", "해당 주문을 찾을 수 없습니다. id=$orderId")
        assertOrderAccess(order, memberId, isStoreAdmin = false)
        if (order.isVisibleToStore) {
            throw ConflictException("ORDER_ALREADY_PLACED", "이미 매장에 접수된 주문이에요. 취소는 매장에 문의해 주세요.")
        }
        if (order.status == OrderStatus.PAYMENT_PENDING) closeUnpaid(order) { order.cancel(CancelReason.CUSTOMER) }
        return OrderDto.OrderResponse.from(order)
    }

    /**
     * 결제 기한이 지난 주문을 만료시키고 true를 돌려준다. 그 사이 결제, 취소됐거나 다른 서버가 먼저 만료시켰으면 false.
     * 결제 승인(PaymentService.confirmPayment)과 같은 행 잠금으로 줄을 서므로 둘 중 하나만 상태를 바꾸고,
     * 쿠폰과 스탬프도 상태를 바꾼 쪽에서 한 번만 돌려준다.
     */
    @Transactional
    fun expireUnpaidOrder(orderId: Long, now: LocalDateTime): Boolean {
        val order = orderRepository.findByIdForUpdate(orderId) ?: return false
        if (order.status != OrderStatus.PAYMENT_PENDING || order.paymentExpiresAt!!.isAfter(now)) return false
        closeUnpaid(order) { order.updateStatus(OrderStatus.EXPIRED) }
        return true
    }

    /** 잠근 결제 대기 주문을 끝낸다. 결제 기한은 남겨 두어 매장에는 계속 보이지 않는다. */
    private fun closeUnpaid(order: Order, close: () -> Unit) {
        close()
        restoreRewards(order)
        publishStatusChanged(order)
    }

    /** 이 요청이 쓰려는 쿠폰이나 스탬프를 회원 본인의 결제 대기 주문이 쓰고 있으면 그 주문 번호. */
    fun findUnpaidOrderHoldingRewards(memberId: Long, couponId: Long?, useStamp: Boolean): String? {
        val holder = couponId?.let {
            orderRepository.findFirstByMemberIdAndStatusAndCouponId(memberId, OrderStatus.PAYMENT_PENDING, it)
        } ?: if (useStamp) {
            orderRepository.findFirstByMemberIdAndStatusAndUseStampTrue(memberId, OrderStatus.PAYMENT_PENDING)
        } else {
            null
        }
        return holder?.id?.toString()
    }

    private fun publishStatusChanged(order: Order) {
        // @LastModifiedDate(updatedAt)를 지금 시점에 반영해, 뒤이어 만드는 SSE 이벤트의 시각이 정확하게 한다.
        orderRepository.flush()
        // 구독자에게 바로 보내지 않고 이벤트만 남긴다. OrderStatusChangedListener가 커밋 뒤에 보낸다.
        applicationEventPublisher.publishEvent(OrderStatusChangedEvent.of(order))
    }

    /** 매장 화면이 그 매장의 새 주문과 상태 변경을 받는 SSE 구독. STORE_ADMIN 본인 매장만 가능. */
    fun subscribeToStoreOrders(storeId: Long, principalStoreId: Long): SseEmitter {
        assertOwnStore(storeId, principalStoreId)
        return orderEventPublisher.subscribeStore(storeId)
    }

    /**
     * 주문 상태 실시간 추적 SSE 구독 (PRD 4.1, F-04).
     * 구독 시점의 현재 상태를 첫 이벤트로 즉시 보내, 이미 상태가 진행된 뒤 접속한 클라이언트도
     * 다음 상태 변경을 기다리지 않고 바로 현재 상태를 알 수 있게 한다.
     */
    fun subscribeToOrderEvents(orderId: Long, principalId: Long, isStoreAdmin: Boolean): SseEmitter =
        orderEventPublisher.subscribe(orderId) {
            val order = findOrderOrThrow(orderId)
            assertOrderAccess(order, principalId, isStoreAdmin)
            OrderDto.OrderTrackingEvent.from(order)
        }

    /** 취소되거나 만료된 주문에서 쓴 쿠폰과 스탬프 리워드를 되돌린다. 결제 환불은 RefundProcessor가 맡는다. */
    private fun restoreRewards(order: Order) {
        order.couponId?.let { couponService.restore(order.memberId, it) }
        if (order.useStamp) {
            memberService.restoreStamp(order.memberId)
        }
    }

    /** 메뉴 가격에 고른 옵션들의 priceDelta를 더한 1개 단가. 옵션 구조는 validateItems()에서 검증한다. */
    private fun unitPrice(menu: Menu, optionChoiceIds: List<Long>): Int =
        toAmount(
            menu.price + menu.optionGroups
                .flatMap { it.choices }
                .filter { choice -> choice.id in optionChoiceIds }
                .sumOf { it.priceDelta.toLong() },
        )

    /**
     * Long으로 계산한 금액을 저장 형식(Int)으로 바꾼다. 음수이거나 Int를 넘으면 잘라 내지 않고 400으로 거절한다.
     * 메뉴와 옵션 가격에는 상한이 없어, 수량 상한만으로는 넘침을 막지 못한다(docs/adr/0016).
     */
    private fun toAmount(amount: Long): Int {
        if (amount !in 0..Int.MAX_VALUE.toLong()) {
            throw BadRequestException("ORDER_AMOUNT_OUT_OF_RANGE", "주문 금액이 받을 수 있는 범위를 벗어났어요. 수량을 줄여 주세요.")
        }
        return amount.toInt()
    }

    /**
     * 매장이 있고 지금 주문을 받는(OPEN) 상태인지 확인한다. 영업 종료(CLOSED)·일시정지(PAUSED) 매장은 409.
     */
    private fun findOpenStoreOrThrow(storeId: Long): Store {
        val store = storeRepository.findByIdOrNull(storeId)
            ?: throw NotFoundException("STORE_NOT_FOUND", "해당 매장을 찾을 수 없습니다. id=$storeId")
        if (store.status != StoreStatus.OPEN) {
            throw ConflictException("STORE_NOT_OPEN", "지금은 주문을 받지 않는 매장이에요.")
        }
        return store
    }

    /**
     * 메뉴별 판매 가능 여부를 확인해 문제 목록을 돌려준다.
     * - 없는 메뉴, 다른 매장 메뉴, 숨김(HIDDEN) 메뉴는 "판매하지 않는 메뉴"로, 품절은 SOLD_OUT으로 알린다.
     * - 옵션 구조(메뉴 소속, 중복, 필수 그룹, 단일 선택)는 화면 상태가 아니라 요청 자체가 잘못된 것이라 400으로 막는다.
     * - 항목 금액이나 합계가 저장할 수 있는 범위를 넘어도 400이다. 쿠폰을 쓰기 전에 여기서 걸러진다.
     */
    private fun validateItems(storeId: Long, items: List<OrderDto.OrderItemCreateRequest>): List<OrderDto.OrderIssue> {
        val issues = mutableListOf<OrderDto.OrderIssue>()
        var itemsAmount = 0L
        items.forEach { itemReq ->
            val menuId = itemReq.menuId!!
            val menu = menuRepository.findByIdOrNull(menuId)
            if (menu == null || menu.category.store.id != storeId || menu.status == MenuStatus.HIDDEN) {
                issues.add(
                    OrderDto.OrderIssue(
                        menuId = menuId.toString(),
                        menuName = menu?.name ?: menuId.toString(),
                        reason = OrderDto.OrderIssueReason.SOLD_OUT,
                        message = "이 매장에서 판매하지 않는 메뉴예요.",
                    )
                )
                return@forEach
            }
            validateOptionStructure(menu, itemReq.optionChoiceIds)
            itemsAmount += toAmount(unitPrice(menu, itemReq.optionChoiceIds).toLong() * itemReq.quantity!!)
            if (menu.status == MenuStatus.SOLD_OUT) {
                issues.add(
                    OrderDto.OrderIssue(
                        menuId = menu.id.toString(),
                        menuName = menu.name,
                        reason = OrderDto.OrderIssueReason.SOLD_OUT,
                        message = "${menu.name}이(가) 품절되었어요.",
                    )
                )
            }

            val soldOutChoice = menu.optionGroups
                .flatMap { it.choices }
                .find { choice -> choice.id in itemReq.optionChoiceIds && choice.isSoldOut }
            if (soldOutChoice != null) {
                issues.add(
                    OrderDto.OrderIssue(
                        menuId = menu.id.toString(),
                        menuName = menu.name,
                        reason = OrderDto.OrderIssueReason.OPTION_SOLD_OUT,
                        message = "${menu.name}의 '${soldOutChoice.label}' 옵션이 품절되었어요.",
                    )
                )
            }
            // NOTE: PRICE_CHANGED는 프론트가 라인별 기대 가격을 보내지 않아(현재 계약상) 비교 대상이 없다.
        }
        toAmount(itemsAmount)
        return issues
    }

    private fun validateOptionStructure(menu: Menu, optionChoiceIds: List<Long>) {
        fun invalid(message: String): Nothing = throw BadRequestException("INVALID_OPTIONS", message)

        if (optionChoiceIds.size != optionChoiceIds.toSet().size) {
            invalid("${menu.name}: 같은 옵션을 두 번 고를 수 없어요.")
        }
        val groupByChoiceId = menu.optionGroups
            .flatMap { group -> group.choices.map { it.id to group } }
            .toMap()
        val unknown = optionChoiceIds.filterNot { it in groupByChoiceId }
        if (unknown.isNotEmpty()) {
            invalid("${menu.name}: 메뉴에 없는 옵션이에요. id=$unknown")
        }
        val selectedCountByGroup = optionChoiceIds.groupingBy { groupByChoiceId.getValue(it).id }.eachCount()
        menu.optionGroups.forEach { group ->
            val count = selectedCountByGroup[group.id] ?: 0
            if (group.required && count == 0) {
                invalid("${menu.name}: '${group.name}' 옵션을 골라 주세요.")
            }
            if (group.type == MenuOptionType.SINGLE && count > 1) {
                invalid("${menu.name}: '${group.name}' 옵션은 하나만 고를 수 있어요.")
            }
        }
    }

    private fun findOrderOrThrow(orderId: Long): Order =
        orderRepository.findByIdOrNull(orderId)
            ?: throw NotFoundException("ORDER_NOT_FOUND", "해당 주문을 찾을 수 없습니다. id=$orderId")

    private fun assertOrderAccess(order: Order, principalId: Long, isStoreAdmin: Boolean) {
        val authorized = if (isStoreAdmin) order.store.id == principalId && order.isVisibleToStore else order.memberId == principalId
        if (!authorized) {
            throw ForbiddenException("ORDER_ACCESS_DENIED", "본인 주문 또는 소속 매장의 주문만 조회할 수 있습니다.")
        }
    }

    private fun assertOwnStore(storeId: Long, principalStoreId: Long) {
        if (storeId != principalStoreId) {
            throw ForbiddenException("STORE_ACCESS_DENIED", "다른 매장의 주문에는 접근할 수 없습니다.")
        }
    }
}
