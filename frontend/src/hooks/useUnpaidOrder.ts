"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { orderApi } from "@/api/orderApi";
import { paymentApi } from "@/api/paymentApi";

/** 결제 대기 주문을 이어서 결제하거나 취소한다. 어느 쪽이든 끝나면 onSettled로 주문 상태를 다시 읽게 한다 */
export function useUnpaidOrder(orderId: string, onSettled: () => Promise<void>) {
  const queryClient = useQueryClient();
  const orderQuery = useQuery({ queryKey: ["orders", "unpaid", orderId], queryFn: () => orderApi.detail(orderId) });

  const afterChange = async () => {
    queryClient.invalidateQueries({ queryKey: ["orders", "history"] });
    queryClient.invalidateQueries({ queryKey: ["auth"] });
    // 상태를 다시 읽지 못해도 결제나 취소 결과를 실패로 보이게 하지 않는다. 화면은 실시간 이벤트로도 바뀐다.
    await onSettled().catch(() => undefined);
  };

  const payMutation = useMutation({
    mutationFn: (amount: number) => paymentApi.payOrder(orderId, amount),
    onSettled: afterChange,
  });
  const cancelMutation = useMutation({
    mutationFn: () => orderApi.cancelUnpaid(orderId),
    onSettled: afterChange,
  });

  return { orderQuery, payMutation, cancelMutation };
}
