package com.gy.smartorder.member

import java.time.LocalDateTime
import com.gy.smartorder.common.exception.ConflictException
import com.gy.smartorder.common.exception.NotFoundException
import com.gy.smartorder.auth.AuthDto
import com.gy.smartorder.coupon.CouponDto
import com.gy.smartorder.coupon.CouponService
import com.gy.smartorder.config.passport.TokenRevocationStore
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class MemberService(
    private val memberRepository: MemberRepository,
    private val couponService: CouponService,
    private val tokenRevocationStore: TokenRevocationStore,
) {
    companion object {
        private const val STAMP_GOAL = 10
        // 프론트 `utils/constants.ts`의 STAMP_REWARD_DISCOUNT와 동일 (스탬프 리워드는 정액 할인).
        private const val STAMP_REWARD_DISCOUNT = 4500
    }

    fun getMe(memberId: Long): MemberDto.MeResponse {
        val member = getMember(memberId)
        return MemberDto.MeResponse(
            user = AuthDto.AuthUserResponse.from(member, isGuest = member.isGuest),
            rewards = getRewards(memberId),
        )
    }

    fun getRewards(memberId: Long): MemberDto.RewardsSummaryResponse {
        val member = getMember(memberId)
        return MemberDto.RewardsSummaryResponse(
            stampCount = member.stampCount,
            stampGoal = STAMP_GOAL,
            availableCouponCount = couponService.getAvailableCoupons(memberId).size,
        )
    }

    /** 주문이 픽업 완료(PICKED_UP) 상태가 될 때 1개 적립된다. DB에서 바로 +1 해서 동시 적립이 사라지지 않는다. */
    @Transactional
    fun earnStamp(memberId: Long) {
        if (memberRepository.addStamps(memberId, 1, LocalDateTime.now()) == 0) {
            throw NotFoundException("MEMBER_NOT_FOUND", "회원 정보를 찾을 수 없습니다.")
        }
    }

    /**
     * 주문 생성 시 스탬프 리워드를 소비하고 할인액을 반환한다. 목표치(10개)를 채우지 못했으면 거부한다.
     * "10개 이상일 때만 10개 빼기"를 조건부 UPDATE 한 문장으로 해서, 동시에 여러 주문이 써도 1건만 성공한다.
     * 실패는 Coupon의 "이미 사용됨"과 같은 ConflictException이라 호출부(OrderService)가 멱등 재조회로 처리할 수 있다.
     * 10개를 넘게 모은 회원은 초과분이 남는다(예전에는 0으로 리셋해 초과분이 사라졌다).
     */
    @Transactional
    fun redeemStamp(memberId: Long): Int {
        if (memberRepository.useStampsIfEnough(memberId, STAMP_GOAL, LocalDateTime.now()) == 1) {
            return STAMP_REWARD_DISCOUNT
        }
        getMember(memberId)
        throw ConflictException("STAMP_NOT_ENOUGH", "스탬프가 아직 다 모이지 않았어요.")
    }

    /** 주문 취소 시 그 주문에서 쓴 스탬프 리워드(목표치 10개)를 되돌린다. 사용 때 정확히 10개를 뺐으므로 그대로 더한다. */
    @Transactional
    fun restoreStamp(memberId: Long) {
        memberRepository.addStamps(memberId, STAMP_GOAL, LocalDateTime.now())
    }

    // 즐겨찾기 도메인 미구현 상태라 항상 빈 배열 반환 (PROGRESS.md 4절 6번 항목).
    fun getFavorites(memberId: Long): List<MemberDto.FavoriteStoreResponse> {
        getMember(memberId)
        return emptyList()
    }

    fun getCoupons(memberId: Long): List<CouponDto.CouponResponse> {
        getMember(memberId)
        return couponService.getAvailableCoupons(memberId)
    }

    @Transactional
    fun updateProfile(memberId: Long, request: MemberDto.UpdateProfileRequest): AuthDto.AuthUserResponse {
        val member = getMember(memberId)
        member.updateProfile(request.nickname, request.phoneNumber)
        return AuthDto.AuthUserResponse.from(member, isGuest = member.isGuest)
    }

    @Transactional
    fun deleteAccount(memberId: Long) {
        val member = getMember(memberId)
        member.updateStatus(MemberStatus.INACTIVE)
        // 탈퇴 전에 발급된 액세스·리프레시 토큰을 모두 무효화한다. Redis 기록에 실패하면 예외로 트랜잭션이
        // 롤백돼 탈퇴 자체가 실패한다 — "탈퇴했는데 토큰은 살아 있는" 상태를 만들지 않는다.
        tokenRevocationStore.revokeAllIssuedBefore(memberId)
    }

    private fun getMember(memberId: Long): Member =
        memberRepository.findById(memberId).orElseThrow {
            NotFoundException("MEMBER_NOT_FOUND", "회원 정보를 찾을 수 없습니다.")
        }
}
