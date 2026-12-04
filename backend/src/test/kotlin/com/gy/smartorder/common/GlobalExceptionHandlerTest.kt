package com.gy.smartorder.common

import com.gy.smartorder.common.exception.ConflictException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus

class GlobalExceptionHandlerTest {

    private val handler = GlobalExceptionHandler()

    @Test
    fun `중복 검증 실패(ConflictException)는 409와 코드로 내려간다`() {
        val res = handler.handleApiException(ConflictException("DUPLICATE_CATEGORY_NAME", "이미 해당 매장에 존재하는 카테고리명입니다."))

        assertThat(res.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(res.body?.code).isEqualTo("DUPLICATE_CATEGORY_NAME")
    }

    @Test
    fun `동시 저장으로 유니크 제약에 걸리면 500이 아니라 409로 내려간다`() {
        val res = handler.handleDataIntegrity(DataIntegrityViolationException("unique"))

        assertThat(res.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(res.body?.code).isEqualTo("DATA_CONFLICT")
    }
}
