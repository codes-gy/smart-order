package com.gy.smartorder.order

import java.security.MessageDigest
import java.util.HexFormat

/**
 * 주문 내용의 지문(SHA-256, 16진수 64자). 같은 멱등성 키로 온 요청이 처음 주문과 같은 내용인지 비교하는 데 쓴다(docs/adr/0015).
 *
 * 항목 순서와 옵션 순서는 주문의 의미를 바꾸지 않으므로 정렬한 뒤 해시한다. 멱등성 키는 내용이 아니라서 뺀다.
 * 값은 숫자, 열거형, 불리언뿐이라 구분자와 섞이지 않는다.
 * 주문 요청에 필드를 더하면 여기에도 더해야 한다. 빠뜨리면 그 필드만 다른 요청을 같은 주문으로 본다.
 */
fun OrderDto.OrderCreateRequest.fingerprint(): String {
    val canonicalItems = items
        .map { "${it.menuId}x${it.quantity}[${it.optionChoiceIds.sorted().joinToString(",")}]" }
        .sorted()
        .joinToString(";")
    val canonical = "store=$storeId|packaging=$packagingType|coupon=$couponId|stamp=$useStamp|items=$canonicalItems"
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()))
}
