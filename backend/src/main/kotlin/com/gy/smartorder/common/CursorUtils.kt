package com.gy.smartorder.common

import java.util.Base64

/** 거리순 매장 목록의 keyset 커서: 직전 페이지 마지막 행의 (거리, id). */
data class StoreCursor(
    val lastDistance: Double,
    val lastId: Long,
)

/**
 * 커서 기반 페이징(PRD 4.3)용 커서 인코더/디코더.
 * 예전에는 offset을 Base64로 감싸기만 해서 사실상 offset 페이징이었다. 지금은 직전 페이지 마지막 행의
 * (거리, id)를 담아 DB가 "그 다음 행부터" 읽게 한다(StoreRepository.findNearestWithin). 클라이언트에게는
 * 여전히 불투명한 문자열이다.
 */
object CursorUtils {
    private val CURSOR_REGEX = Regex("""^\{"d":([0-9.Ee+-]+),"id":(\d+)}$""")

    fun encode(cursor: StoreCursor): String {
        // Double.toString은 같은 값으로 되돌아오는(round-trip) 가장 짧은 표현이라, DB가 다시 계산한 거리와 정확히 비교할 수 있다.
        val json = "{\"d\":${cursor.lastDistance},\"id\":${cursor.lastId}}"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    /** 비어 있거나 파싱할 수 없는(예전 offset 형식 포함) 커서는 첫 페이지(null)로 취급한다. */
    fun decode(cursor: String?): StoreCursor? {
        if (cursor.isNullOrBlank()) return null
        return runCatching {
            val json = String(Base64.getUrlDecoder().decode(cursor), Charsets.UTF_8)
            val match = CURSOR_REGEX.find(json) ?: return null
            val distance = match.groupValues[1].toDouble()
            val id = match.groupValues[2].toLong()
            if (distance.isFinite()) StoreCursor(distance, id) else null
        }.getOrNull()
    }
}
