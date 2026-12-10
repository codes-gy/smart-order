package com.gy.smartorder.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CursorUtilsTest {

    @Test
    fun `인코딩한 커서를 디코딩하면 마지막 거리와 id를 그대로 돌려준다`() {
        val cursor = CursorUtils.encode(StoreCursor(lastDistance = 1234.5678901234567, lastId = 42L))
        assertThat(CursorUtils.decode(cursor)).isEqualTo(StoreCursor(1234.5678901234567, 42L))
    }

    @Test
    fun `커서가 null이면 첫 페이지(null)로 취급한다`() {
        assertThat(CursorUtils.decode(null)).isNull()
    }

    @Test
    fun `커서가 빈 문자열이면 첫 페이지(null)로 취급한다`() {
        assertThat(CursorUtils.decode("")).isNull()
    }

    @Test
    fun `깨진 커서는 예외를 던지지 않고 첫 페이지(null)로 취급한다`() {
        assertThat(CursorUtils.decode("not-a-valid-cursor!!")).isNull()
    }

    @Test
    fun `예전 offset 형식 커서는 첫 페이지(null)로 취급한다`() {
        val legacy = java.util.Base64.getEncoder().encodeToString("""{"offset":30}""".toByteArray())
        assertThat(CursorUtils.decode(legacy)).isNull()
    }
}
