import type { CreateOrderRequest } from "@/types/order.types";

/**
 * 주문 생성(POST /orders) 등 멱등성이 필요한 요청에 사용하는 키 유틸.
 * 결제 대기 중 중복 클릭/재시도가 발생해도 서버가 같은 응답을 반환하도록
 * 체크아웃 1회 시도당 하나의 키만 발급해서 재사용해야 한다.
 */
export function createIdempotencyKey(): string {
  return crypto.randomUUID();
}

/** 주문 시도 하나: 보낸 키와 그 키로 보낸 주문 내용 */
export interface OrderAttempt {
  key: string;
  content: string;
}

/**
 * 이번 주문에 쓸 멱등성 키를 정한다. 직전 시도와 내용이 같으면(재시도) 그 키를 다시 쓰고, 내용이 바뀌었으면
 * 새 키를 만든다. 서버는 같은 키에 다른 내용이 오면 409 IDEMPOTENCY_KEY_REUSED로 거절한다.
 * 서버와 같이 항목 순서와 옵션 순서는 내용으로 치지 않는다.
 */
export function idempotencyKeyFor(
  previous: OrderAttempt | null,
  order: Omit<CreateOrderRequest, "idempotencyKey">,
): OrderAttempt {
  const items = order.items
    .map((item) => JSON.stringify([item.menuId, item.quantity, [...item.optionChoiceIds].sort()]))
    .sort();
  const content = JSON.stringify([order.storeId, items, order.packagingType, order.couponId, order.useStamp]);
  return previous?.content === content ? previous : { key: createIdempotencyKey(), content };
}
