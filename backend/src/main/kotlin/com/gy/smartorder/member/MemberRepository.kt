package com.gy.smartorder.member

import java.time.LocalDateTime
import org.springframework.data.repository.query.Param
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.Modifying
import com.gy.smartorder.member.Member
import com.gy.smartorder.member.SocialProvider
import org.springframework.data.jpa.repository.JpaRepository

interface MemberRepository : JpaRepository<Member, Long> {
    fun findByEmail(email: String): Member?
    fun findBySocialProviderAndSocialId(socialProvider: SocialProvider, socialId: String): Member?
    fun findByPhoneNumber(phoneNumber: String): Member?

    /**
     * 스탬프 개수는 읽어서 더하지 않고 DB에서 바로 더하거나 뺀다(조건부 UPDATE). 영향받은 행 수를 돌려준다.
     * 엔티티를 읽어 고친 뒤 저장하면 동시에 들어온 적립·사용이 서로를 덮어써(lost update) 사라지거나 두 번 쓰인다.
     */
    @Modifying(flushAutomatically = true)
    @Query("update Member m set m.stampCount = m.stampCount + :amount, m.modifiedDate = :now where m.id = :id")
    fun addStamps(@Param("id") id: Long, @Param("amount") amount: Int, @Param("now") now: LocalDateTime): Int

    /** 스탬프가 [amount]개 이상 있을 때만 그만큼 뺀다. 부족하거나 동시 요청이 먼저 썼으면 0을 돌려준다. */
    @Modifying(flushAutomatically = true)
    @Query(
        "update Member m set m.stampCount = m.stampCount - :amount, m.modifiedDate = :now " +
            "where m.id = :id and m.stampCount >= :amount"
    )
    fun useStampsIfEnough(@Param("id") id: Long, @Param("amount") amount: Int, @Param("now") now: LocalDateTime): Int
}