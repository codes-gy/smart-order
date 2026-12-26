import { ApiError } from "@/types/common.types";

/** 결제 실패 뒤 화면이 할 일 */
export interface CheckoutRecovery {
  /** 쓰던 멱등성 키를 다시 쓸지. 같은 키로 다시 보내도 결과가 같은 오류에서만 버린다 */
  keepKey: boolean;
  /** retry: 다시 결제, history: 주문 내역 확인, unpaidOrder: 결제 대기 주문으로 이동 */
  next: "retry" | "history" | "unpaidOrder";
  unpaidOrderId?: string;
}

export function checkoutRecovery(error: unknown): CheckoutRecovery {
  if (!(error instanceof ApiError)) return { keepKey: true, next: "retry" };
  switch (error.code) {
    // 그 키로 만든 주문이 만료되거나 취소됐다. 다시 누르면 새 주문을 만든다.
    case "ORDER_EXPIRED":
    case "ORDER_CANCELLED":
      return { keepKey: false, next: "retry" };
    // 같은 키로 이미 다른 내용의 주문이 들어가 있다. 그 주문이 남아 있으니 내역을 먼저 보게 한다.
    case "IDEMPOTENCY_KEY_REUSED":
      return { keepKey: false, next: "history" };
    case "REWARD_HELD_BY_UNPAID_ORDER": {
      const unpaidOrderId = error.details?.orderId?.[0];
      return unpaidOrderId ? { keepKey: true, next: "unpaidOrder", unpaidOrderId } : { keepKey: true, next: "history" };
    }
    default:
      return { keepKey: true, next: "retry" };
  }
}
