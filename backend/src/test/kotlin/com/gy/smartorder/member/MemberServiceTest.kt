package com.gy.smartorder.member

import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.NotFoundException
import com.gy.smartorder.coupon.CouponRepository
import com.gy.smartorder.coupon.CouponService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager

/**
 * 스탬프 적립·사용이 조건부 UPDATE(쿼리)로 바뀌어 실제 리포지토리 + 임베디드 H2로 검증한다.
 */
@DataJpaTest
class MemberServiceTest @Autowired constructor(
    private val memberRepository: MemberRepository,
    private val couponRepository: CouponRepository,
    private val em: TestEntityManager,
) {
    private lateinit var memberService: MemberService

    @BeforeEach
    fun setUp() {
        memberService = MemberService(memberRepository, CouponService(couponRepository))
    }

    private fun saveMember(stampCount: Int = 0): Long =
        memberRepository.saveAndFlush(Member(nickname = "테스터", stampCount = stampCount)).id!!

    private fun stampsOf(id: Long): Int {
        em.clear()
        return memberRepository.findById(id).get().stampCount
    }

    @Test
    fun `주문이 픽업 완료되면 스탬프가 1개 늘어난다`() {
        val id = saveMember(stampCount = 3)

        memberService.earnStamp(id)

        assertThat(stampsOf(id)).isEqualTo(4)
    }

    @Test
    fun `없는 회원에게 적립하면 NotFoundException을 던진다`() {
        assertThatThrownBy { memberService.earnStamp(999_999L) }
            .isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `스탬프가 목표치를 채웠으면 소비하고 고정 할인액을 반환한다`() {
        val id = saveMember(stampCount = 10)

        val discount = memberService.redeemStamp(id)

        assertThat(discount).isEqualTo(4500)
        assertThat(stampsOf(id)).isEqualTo(0)
    }

    @Test
    fun `목표치보다 많이 모았으면 리워드를 써도 초과분은 남는다`() {
        val id = saveMember(stampCount = 13)

        memberService.redeemStamp(id)

        assertThat(stampsOf(id)).isEqualTo(3)
    }

    @Test
    fun `스탬프가 목표치보다 부족하면 ConflictException을 던진다`() {
        val id = saveMember(stampCount = 9)

        assertThatThrownBy { memberService.redeemStamp(id) }
            .isInstanceOf(ConflictException::class.java)
        assertThat(stampsOf(id)).isEqualTo(9)
    }

    @Test
    fun `리워드 조회 시 실제 스탬프 개수와 목표치(10), 보유 쿠폰 수를 반환한다`() {
        val id = saveMember(stampCount = 7)

        val rewards = memberService.getRewards(id)

        assertThat(rewards.stampCount).isEqualTo(7)
        assertThat(rewards.stampGoal).isEqualTo(10)
        assertThat(rewards.availableCouponCount).isEqualTo(0)
    }

    @Test
    fun `주문 취소로 스탬프 리워드를 되돌리면 사용 전 개수로 돌아간다`() {
        val id = saveMember(stampCount = 12)
        memberService.redeemStamp(id)

        memberService.restoreStamp(id)

        assertThat(stampsOf(id)).isEqualTo(12)
    }
}
