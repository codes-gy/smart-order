package com.gy.smartorder.concurrency

import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.order.Order
import com.gy.smartorder.order.OrderDto
import com.gy.smartorder.order.OrderRepository
import com.gy.smartorder.order.OrderService
import com.gy.smartorder.order.OrderStatus
import com.gy.smartorder.store.Store
import com.gy.smartorder.store.StoreRepository
import com.gy.smartorder.store.StoreStatus
import com.gy.smartorder.support.runConcurrently
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.time.LocalTime

/**
 * 같은 주문의 상태 변경이 동시에 들어와도(POS 두 대, 더블 클릭, 재시도) 전이에 딸린 부수 효과
 * (취소 시 스탬프 10개 복원, 픽업 시 스탬프 1개 적립)는 한 번만 일어나야 한다.
 * 주문을 잠그지 않고 읽으면 두 요청이 같은 이전 상태를 보고 둘 다 전이에 성공한다.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderStatusConcurrencyTest @Autowired constructor(
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    private val storeRepository: StoreRepository,
    private val memberRepository: MemberRepository,
) {
    private val threads = 8

    private fun newStore(): Store = storeRepository.save(
        Store(
            name = "동시 상태 변경점",
            address = "서울시 강남구",
            phone = "02-0000-0000",
            status = StoreStatus.OPEN,
            businessNumber = "OS-${System.nanoTime()}",
            latitude = 37.5,
            longitude = 127.0,
            openTime = LocalTime.of(9, 0),
            closeTime = LocalTime.of(22, 0),
        ),
    )

    private fun newMember(stampCount: Int): Member = memberRepository.save(
        Member(nickname = "상태경합", phoneNumber = "011${System.nanoTime() % 100_000_000}", stampCount = stampCount),
    )

    private fun newOrder(store: Store, member: Member, status: OrderStatus, useStamp: Boolean): Order =
        orderRepository.save(
            Order(
                store = store,
                memberId = member.id!!,
                status = status,
                useStamp = useStamp,
                idempotencyKey = "status-race-${System.nanoTime()}",
            ),
        )

    private fun change(order: Order, status: OrderStatus) =
        orderService.updateOrderStatus(order.id, OrderDto.OrderStatusUpdateRequest(status), order.store.id)

    @Test
    fun `같은 주문을 동시에 여러 번 취소해도 스탬프는 한 번만 되돌린다`() {
        val store = newStore()
        // 스탬프 10개를 써서 주문했다(사용 후 0개). 취소되면 정확히 10개로 돌아와야 한다.
        val member = newMember(0)
        val order = newOrder(store, member, OrderStatus.PREPARING, useStamp = true)

        runConcurrently(threads) { change(order, OrderStatus.CANCELLED) }

        assertThat(orderRepository.findById(order.id).get().status).isEqualTo(OrderStatus.CANCELLED)
        assertThat(memberRepository.findById(member.id!!).get().stampCount).isEqualTo(10)
    }

    @Test
    fun `같은 주문을 동시에 여러 번 픽업 완료해도 스탬프는 한 번만 적립된다`() {
        val store = newStore()
        val member = newMember(0)
        val order = newOrder(store, member, OrderStatus.READY, useStamp = false)

        runConcurrently(threads) { change(order, OrderStatus.PICKED_UP) }

        assertThat(orderRepository.findById(order.id).get().status).isEqualTo(OrderStatus.PICKED_UP)
        assertThat(memberRepository.findById(member.id!!).get().stampCount).isEqualTo(1)
    }
}
