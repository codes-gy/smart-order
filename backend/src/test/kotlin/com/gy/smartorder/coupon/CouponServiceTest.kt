package com.gy.smartorder.coupon

import com.gy.smartorder.common.exception.BadRequestException
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.NotFoundException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import java.time.LocalDateTime

/**
 * 쿠폰 사용 처리가 조건부 UPDATE(쿼리)로 바뀌어 Mockito로는 검증할 수 없어서, 실제 리포지토리 + 임베디드 H2로 본다.
 */
@DataJpaTest
class CouponServiceTest @Autowired constructor(
    private val couponRepository: CouponRepository,
    private val em: TestEntityManager,
) {
    private lateinit var couponService: CouponService

    @BeforeEach
    fun setUp() {
        couponService = CouponService(couponRepository)
    }

    private fun saveCoupon(
        memberId: Long = 1L,
        discountAmount: Int = 2000,
        expiresAt: LocalDateTime = LocalDateTime.now().plusDays(30),
        usedAt: LocalDateTime? = null,
    ): Coupon = couponRepository.saveAndFlush(
        Coupon(
            memberId = memberId,
            name = "웰컴 2,000원 할인 쿠폰",
            discountAmount = discountAmount,
            expiresAt = expiresAt,
            usedAt = usedAt,
        ),
    )

    private fun reload(id: Long): Coupon {
        em.clear()
        return couponRepository.findById(id).get()
    }

    @Test
    fun `신규 회원 생성 시 웰컴 쿠폰을 발급한다`() {
        couponService.issueWelcomeCoupon(77L)

        assertThat(couponService.getAvailableCoupons(77L)).hasSize(1)
    }

    @Test
    fun `사용 가능한 쿠폰 목록을 조회한다`() {
        saveCoupon(memberId = 2L)
        saveCoupon(memberId = 2L, usedAt = LocalDateTime.now())
        saveCoupon(memberId = 2L, expiresAt = LocalDateTime.now().minusDays(1))

        val result = couponService.getAvailableCoupons(2L)

        assertThat(result).hasSize(1)
        assertThat(result[0].discountAmount).isEqualTo(2000)
    }

    @Test
    fun `본인 소유의 유효한 쿠폰을 사용하면 할인액을 반환하고 사용 처리한다`() {
        val target = saveCoupon()

        val discount = couponService.redeem(memberId = 1L, couponId = target.id)

        assertThat(discount).isEqualTo(2000)
        assertThat(reload(target.id).isUsed).isTrue()
    }

    @Test
    fun `존재하지 않거나 본인 소유가 아닌 쿠폰이면 NotFoundException을 던진다`() {
        val target = saveCoupon(memberId = 1L)

        assertThatThrownBy { couponService.redeem(memberId = 2L, couponId = target.id) }
            .isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy { couponService.redeem(memberId = 1L, couponId = 999_999L) }
            .isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `이미 사용한 쿠폰이면 ConflictException을 던진다`() {
        val target = saveCoupon(usedAt = LocalDateTime.now().minusDays(1))

        assertThatThrownBy { couponService.redeem(memberId = 1L, couponId = target.id) }
            .isInstanceOf(ConflictException::class.java)
    }

    @Test
    fun `같은 쿠폰을 두 번째로 쓰면 ConflictException을 던진다`() {
        val target = saveCoupon()
        couponService.redeem(memberId = 1L, couponId = target.id)

        assertThatThrownBy { couponService.redeem(memberId = 1L, couponId = target.id) }
            .isInstanceOf(ConflictException::class.java)
    }

    @Test
    fun `만료된 쿠폰이면 BadRequestException을 던진다`() {
        val target = saveCoupon(expiresAt = LocalDateTime.now().minusDays(1))

        assertThatThrownBy { couponService.redeem(memberId = 1L, couponId = target.id) }
            .isInstanceOf(BadRequestException::class.java)
        assertThat(reload(target.id).isUsed).isFalse()
    }

    @Test
    fun `주문 취소로 쿠폰을 되돌리면 다시 사용할 수 있는 상태가 된다`() {
        val used = saveCoupon(usedAt = LocalDateTime.now())

        couponService.restore(1L, used.id)

        assertThat(reload(used.id).isUsed).isFalse()
    }
}
