import { describe, expect, it } from "vitest";
import { checkoutRecovery } from "@/utils/checkoutError";
import { ApiError } from "@/types/common.types";

const conflict = (code: string, details?: Record<string, string[]>) => new ApiError(409, { code, message: "", details });

describe("checkoutRecovery", () => {
  it("네트워크 오류나 모르는 오류는 같은 키로 다시 결제한다", () => {
    expect(checkoutRecovery(new ApiError(0, { code: "NETWORK_ERROR", message: "" }))).toEqual({ keepKey: true, next: "retry" });
    expect(checkoutRecovery(new Error("x"))).toEqual({ keepKey: true, next: "retry" });
  });

  it.each(["ORDER_EXPIRED", "ORDER_CANCELLED"])("%s이면 그 주문은 끝났으므로 새 키로 다시 주문한다", (code) => {
    expect(checkoutRecovery(conflict(code))).toEqual({ keepKey: false, next: "retry" });
  });

  it("키가 다른 주문에 쓰였으면 키를 버리고 주문 내역을 보게 한다", () => {
    expect(checkoutRecovery(conflict("IDEMPOTENCY_KEY_REUSED"))).toEqual({ keepKey: false, next: "history" });
  });

  it("결제 대기 주문이 쿠폰을 쓰고 있으면 그 주문으로 보낸다", () => {
    expect(checkoutRecovery(conflict("REWARD_HELD_BY_UNPAID_ORDER", { orderId: ["42"] }))).toEqual({
      keepKey: true,
      next: "unpaidOrder",
      unpaidOrderId: "42",
    });
    // 주문 번호가 없으면 내역에서 찾게 한다
    expect(checkoutRecovery(conflict("REWARD_HELD_BY_UNPAID_ORDER"))).toEqual({ keepKey: true, next: "history" });
  });
});
