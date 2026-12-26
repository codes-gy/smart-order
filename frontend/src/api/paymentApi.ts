import { apiRequest } from "@/api/apiClient";
import type { ConfirmPaymentRequest, ConfirmPaymentResponse } from "@/types/order.types";

/**
 * 결제 도메인 API 파사드 (PRD 6.B, 4.2). PG SDK 연동 전이라 paymentKey는 화면에서 만든 값이고,
 * 백엔드는 주문 금액과 결제 금액이 같은지만 확인해 결제 기록을 남긴다.
 */
export const paymentApi = {
  /** PG SDK 연동 전이라 결제 키를 여기서 만든다. 백엔드는 금액 일치만 확인해 결제 기록을 남긴다. */
  payOrder: (orderId: string, amount: number): Promise<ConfirmPaymentResponse> =>
    paymentApi.confirm({ orderId, amount, paymentKey: `pending-pg-${crypto.randomUUID()}` }),

  confirm: (request: ConfirmPaymentRequest): Promise<ConfirmPaymentResponse> =>
    apiRequest<ConfirmPaymentResponse, unknown>("/payments/confirm", {
      method: "POST",
      body: { orderId: Number(request.orderId), paymentKey: request.paymentKey, amount: request.amount },
    }),
};
