package com.gy.smartorder.common.exception

import org.springframework.http.HttpStatus

/**
 * 도메인 전역에서 쓰는 공통 API 예외.
 * `GlobalExceptionHandler`가 이 타입을 잡아 프론트 `ApiErrorBody`({ code, message, details? }) 규격으로 변환한다.
 */
open class ApiException(
    val status: HttpStatus,
    val code: String,
    message: String,
    val details: Map<String, List<String>>? = null,
) : RuntimeException(message)

class NotFoundException(code: String, message: String) : ApiException(HttpStatus.NOT_FOUND, code, message)

class BadRequestException(code: String, message: String) : ApiException(HttpStatus.BAD_REQUEST, code, message)

class UnauthorizedException(code: String, message: String) : ApiException(HttpStatus.UNAUTHORIZED, code, message)

/** 인증은 됐지만(로그인 상태) 해당 리소스에 대한 권한이 없는 경우 (예: 다른 매장의 STORE_ADMIN 토큰). */
class ForbiddenException(code: String, message: String) : ApiException(HttpStatus.FORBIDDEN, code, message)

/** 요청 자체는 유효하지만 현재 서버 상태와 충돌하는 경우 (예: 주문 검증 실패, 품절 등). */
class ConflictException(
    code: String,
    message: String,
    details: Map<String, List<String>>? = null,
) : ApiException(HttpStatus.CONFLICT, code, message, details)

/** 요청을 판단하는 데 필요한 외부 저장소(예: 토큰 무효화 상태를 담은 Redis)에 닿지 못한 경우. */
class ServiceUnavailableException(code: String, message: String) : ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message)

/** 요청 횟수 제한을 넘은 경우 (예: SMS 인증번호 발송·검증 남용). */
class TooManyRequestsException(code: String, message: String) : ApiException(HttpStatus.TOO_MANY_REQUESTS, code, message)
