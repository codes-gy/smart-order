package com.gy.smartorder.concurrency

import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.coupon.Coupon
import com.gy.smartorder.coupon.CouponRepository
import com.gy.smartorder.coupon.CouponService
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.MemberRepository
import com.gy.smartorder.member.MemberService
import com.gy.smartorder.support.runConcurrently
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.time.LocalDateTime

/**
 * 쿠폰·스탬프를 실제 DB(기본 H2, 환경변수로 PostgreSQL)에 두고 여러 스레드가 동시에 쓰게 해,
 * check-then-act 경합으로 리워드가 두 번 쓰이거나 적립이 사라지지 않는지 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
class RewardConcurrencyTest @Autowired constructor(
    private val couponService: CouponService,
    private val couponRepository: CouponRepository,
    private val memberService: MemberService,
    private val memberRepository: MemberRepository,
) {
    private val threads = 16

    private fun newMember(stampCount: Int): Member = memberRepository.save(
        Member(nickname = "동시성", phoneNumber = "010${System.nanoTime() % 100_000_000}", stampCount = stampCount),
    )

    @Test
    fun `같은 쿠폰을 동시에 여러 번 쓰면 한 번만 성공한다`() {
        val member = newMember(0)
        val coupon = couponRepository.save(
            Coupon(memberId = member.id!!, name = "2,000원", discountAmount = 2000, expiresAt = LocalDateTime.now().plusDays(1)),
        )

        val results = runConcurrently(threads) { couponService.redeem(member.id!!, coupon.id) }

        assertThat(results.count { it.isSuccess }).isEqualTo(1)
        assertThat(results.filter { it.isFailure }.map { it.exceptionOrNull() })
            .allMatch { it is ConflictException }
        assertThat(couponRepository.findById(coupon.id).get().isUsed).isTrue()
    }

    @Test
    fun `스탬프 10개로 동시에 여러 번 리워드를 쓰면 한 번만 할인된다`() {
        val member = newMember(10)

        val results = runConcurrently(threads) { memberService.redeemStamp(member.id!!) }

        assertThat(results.count { it.isSuccess }).isEqualTo(1)
        assertThat(memberRepository.findById(member.id!!).get().stampCount).isEqualTo(0)
    }

    @Test
    fun `스탬프를 동시에 적립해도 한 건도 사라지지 않는다`() {
        val member = newMember(0)

        val results = runConcurrently(threads) { memberService.earnStamp(member.id!!) }

        assertThat(results).allMatch { it.isSuccess }
        assertThat(memberRepository.findById(member.id!!).get().stampCount).isEqualTo(threads)
    }
}
