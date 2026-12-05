package com.gy.smartorder.coupon

import org.springframework.data.repository.query.Param
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDateTime

interface CouponRepository : JpaRepository<Coupon, Long> {
    fun findByMemberIdAndUsedAtIsNullAndExpiresAtAfterOrderByExpiresAtAsc(
        memberId: Long,
        now: LocalDateTime,
    ): List<Coupon>

    fun findByIdAndMemberId(id: Long, memberId: Long): Coupon?

    /**
     * 아직 안 썼고 만료되지 않은 본인 쿠폰일 때만 사용 처리한다(조건부 UPDATE). 영향받은 행 수를 돌려준다.
     * 읽고-검사하고-쓰는 대신 DB가 한 문장으로 판단하므로, 동시에 여러 주문이 같은 쿠폰을 써도 1건만 성공한다.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        "update Coupon c set c.usedAt = :now " +
            "where c.id = :id and c.memberId = :memberId and c.usedAt is null and c.expiresAt > :now"
    )
    fun markUsedIfAvailable(@Param("id") id: Long, @Param("memberId") memberId: Long, @Param("now") now: LocalDateTime): Int

    /** 사용된 쿠폰만 미사용으로 되돌린다. 영향받은 행 수를 돌려준다. */
    @Modifying(flushAutomatically = true)
    @Query("update Coupon c set c.usedAt = null where c.id = :id and c.memberId = :memberId and c.usedAt is not null")
    fun markUnusedIfUsed(@Param("id") id: Long, @Param("memberId") memberId: Long): Int
}
