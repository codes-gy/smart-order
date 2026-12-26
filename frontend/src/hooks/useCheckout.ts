"use client";

import { useMemo, useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { orderApi } from "@/api/orderApi";
import { paymentApi } from "@/api/paymentApi";
import { useCouponDiscount } from "@/hooks/useCoupons";
import { STAMP_REWARD_DISCOUNT } from "@/utils/constants";
import { useCart, type UseCartResult } from "@/hooks/useCart";
import { checkoutRecovery, type CheckoutRecovery } from "@/utils/checkoutError";
import { idempotencyKeyFor, type OrderAttempt } from "@/utils/idempotency";
import { ApiError } from "@/types/common.types";
import type { PaymentMethod } from "@/types/payment.types";
import type { OrderLineItemInput, ValidateOrderIssue } from "@/types/order.types";

export type CheckoutStep = "review" | "processing" | "success";

export interface UseCheckoutResult {
  cart: UseCartResult;
  paymentMethod: PaymentMethod;
  setPaymentMethod: (method: PaymentMethod) => void;
  step: CheckoutStep;
  isValidating: boolean;
  isOrderValid: boolean;
  issues: ValidateOrderIssue[];
  revalidate: () => void;
  couponDiscount: number;
  stampDiscount: number;
  estimatedTotal: number;
  submit: () => void;
  isSubmitting: boolean;
  isError: boolean;
  error: unknown;
  /** 실패했을 때 고객에게 권할 다음 행동 */
  recovery: CheckoutRecovery;
  completedOrderId: string | null;
  completedTotal: number | null;
  goToHome: () => void;
  viewTracking: () => void;
  viewHistory: () => void;
  viewUnpaidOrder: () => void;
}

/** 결제하기(F-03) 흐름: 재검증 -> 주문 생성(멱등) -> 결제 승인(0원이면 생략) -> 완료 */
export function useCheckout(): UseCheckoutResult {
  const router = useRouter();
  const queryClient = useQueryClient();
  const cart = useCart();
  const [paymentMethod, setPaymentMethod] = useState<PaymentMethod>("KAKAO_PAY");
  const [step, setStep] = useState<CheckoutStep>("review");
  const [completedOrderId, setCompletedOrderId] = useState<string | null>(null);
  const [completedTotal, setCompletedTotal] = useState<number | null>(null);
  // 결제 재시도 시에도 같은 키를 재사용해야 서버가 중복 주문을 만들지 않는다 (X-Idempotency-Key).
  // 그 사이 주문 내용이 바뀌었으면 다른 주문이므로 새 키를 쓴다.
  const attemptRef = useRef<OrderAttempt | null>(null);

  const orderItems: OrderLineItemInput[] = useMemo(
    () =>
      cart.items.map((line) => ({
        menuId: line.menuId,
        quantity: line.quantity,
        optionChoiceIds: line.selections.flatMap((selection) => selection.choiceIds),
      })),
    [cart.items],
  );

  const validateQuery = useQuery({
    queryKey: ["orders", "validate", cart.storeId, orderItems],
    queryFn: () => orderApi.validate({ storeId: cart.storeId as string, items: orderItems }),
    enabled: Boolean(cart.storeId) && orderItems.length > 0,
  });

  const couponDiscount = useCouponDiscount(cart.couponId);
  const stampDiscount = cart.useStamp ? STAMP_REWARD_DISCOUNT : 0;
  const estimatedTotal = Math.max(0, cart.subtotal - couponDiscount - stampDiscount);

  const checkoutMutation = useMutation({
    mutationFn: async () => {
      if (!cart.storeId) {
        throw new ApiError(400, { code: "EMPTY_CART", message: "장바구니가 비어있어요." });
      }

      const content = {
        storeId: cart.storeId,
        items: orderItems,
        packagingType: cart.packagingType,
        couponId: cart.couponId,
        useStamp: cart.useStamp,
      };
      attemptRef.current = idempotencyKeyFor(attemptRef.current, content);

      const order = await orderApi.create({ ...content, idempotencyKey: attemptRef.current.key });

      // 0원 주문은 만들 때 바로 매장에 접수된다.
      if (order.totalAmount > 0) await paymentApi.payOrder(order.orderId, order.totalAmount);

      return { order };
    },
    onMutate: () => setStep("processing"),
    onSuccess: ({ order }) => {
      setCompletedOrderId(order.orderId);
      setCompletedTotal(order.totalAmount);
      setStep("success");
      attemptRef.current = null;
      cart.clear();
    },
    onError: (error) => {
      // 키는 버리지 않는다: 재시도 시 동일 키로 요청해 멱등성을 지킨다.
      // 같은 키로는 몇 번을 다시 보내도 거절되는 오류에서만 버린다(checkoutRecovery).
      if (!checkoutRecovery(error).keepKey) {
        attemptRef.current = null;
        // 주문이 끝나면서 쿠폰과 스탬프가 돌아왔다.
        queryClient.invalidateQueries({ queryKey: ["auth"] });
      }
      setStep("review");
    },
    // 결제에 실패해도 결제 대기 주문은 남으므로 내역에서 바로 보이게 한다.
    onSettled: () => queryClient.invalidateQueries({ queryKey: ["orders", "history"] }),
  });

  const recovery = checkoutRecovery(checkoutMutation.error);

  return {
    cart,
    paymentMethod,
    setPaymentMethod,
    step,
    isValidating: validateQuery.isPending,
    isOrderValid: validateQuery.data?.isValid ?? true,
    issues: validateQuery.data?.issues ?? [],
    revalidate: () => validateQuery.refetch(),
    couponDiscount,
    stampDiscount,
    estimatedTotal,
    submit: () => checkoutMutation.mutate(),
    isSubmitting: checkoutMutation.isPending,
    isError: checkoutMutation.isError,
    error: checkoutMutation.error,
    recovery,
    completedOrderId,
    completedTotal,
    goToHome: () => router.push("/"),
    viewTracking: () => router.push(completedOrderId ? `/orders/${completedOrderId}/track` : "/"),
    viewHistory: () => router.push("/orders/history"),
    viewUnpaidOrder: () => router.push(`/orders/${recovery.unpaidOrderId}/track`),
  };
}
