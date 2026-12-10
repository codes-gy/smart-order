package com.gy.smartorder.auth.oauth

import com.gy.smartorder.common.exception.UnauthorizedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

/**
 * 카카오 /v1/user/access_token_info 응답의 app_id가 우리 앱이 아니면, 다른 앱에서 발급된 토큰을 가져온
 * 토큰 치환(token substitution)이라 거부해야 한다.
 */
class KakaoTokenVerifierTest {

    private val ourAppId = 123456L

    private fun verifierRespondingWith(json: String): KakaoTokenVerifier {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server.expect(requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON))
        return KakaoTokenVerifier(builder, ourAppId.toString())
    }

    @Test
    fun `우리 앱에서 발급된 토큰이면 카카오 회원 번호를 돌려준다`() {
        val verifier = verifierRespondingWith("""{"id": 9876, "expires_in": 3600, "app_id": $ourAppId}""")

        assertThat(verifier.verify("token")).isEqualTo("9876")
    }

    @Test
    fun `다른 카카오 앱에서 발급된 토큰이면 거부한다`() {
        val verifier = verifierRespondingWith("""{"id": 9876, "expires_in": 3600, "app_id": 999}""")

        assertThatThrownBy { verifier.verify("token") }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `응답에 app_id가 없으면 거부한다`() {
        val verifier = verifierRespondingWith("""{"id": 9876, "expires_in": 3600}""")

        assertThatThrownBy { verifier.verify("token") }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `앱 ID 설정이 비어 있으면 검증하지 않고 실패한다`() {
        val builder = RestClient.builder()
        MockRestServiceServer.bindTo(builder).build()

        assertThatThrownBy { KakaoTokenVerifier(builder, "").verify("token") }
            .isInstanceOf(IllegalStateException::class.java)
    }
}
