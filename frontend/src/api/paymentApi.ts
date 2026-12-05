import { apiRequest } from "@/api/apiClient";
import type { ConfirmPaymentRequest, ConfirmPaymentResponse } from "@/types/order.types";

/**
 * 결제 도메인 API 파사드 (PRD 6.B, 4.2). PG SDK 연동 전이라 paymentKey는 화면에서 만든 값이고,
 * 백엔드는 주문 금액과 결제 금액이 같은지만 확인해 결제 기록을 남긴다.
 */
export const paymentApi = {
  confirm: (request: ConfirmPaymentRequest): Promise<ConfirmPaymentResponse> =>
    apiRequest<ConfirmPaymentResponse, unknown>("/payments/confirm", {
      method: "POST",
      body: { orderId: Number(request.orderId), paymentKey: request.paymentKey, amount: request.amount },
    }),
};
