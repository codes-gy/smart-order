package com.gy.smartorder.config.observability

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/**
 * prod에서 쓰는 구조화 로그(ECS JSON)에 요청 ID가 함께 찍히는지 본다. 로그 수집기가 요청 하나의 로그를 묶을 수 있어야 한다.
 */
@SpringBootTest(properties = ["logging.structured.format.console=ecs"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension::class)
class StructuredLoggingTest @Autowired constructor(
    private val mockMvc: MockMvc,
) {
    @Test
    fun `로그는 한 줄 JSON이고 그 요청의 requestId가 들어 있다`(output: CapturedOutput) {
        // SMS 발송은 Redis가 없어 실패하지만, 요청 처리 중 남는 로그(경고 등)에 requestId가 붙는지만 본다.
        mockMvc.perform(
            post("/auth/sms/send").header("X-Request-Id", "log-test-req-1")
                .contentType("application/json").content("""{"phoneNumber":"010-1234-5678"}"""),
        )

        val line = output.out.lines().firstOrNull { it.contains("log-test-req-1") }
        assertThat(line).isNotNull()
        assertThat(line!!.trim()).startsWith("{").endsWith("}")
        assertThat(line).contains("\"requestId\":\"log-test-req-1\"")
    }
}
