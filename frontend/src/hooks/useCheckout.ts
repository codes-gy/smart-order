"use client";

import { useMemo, useRef, useState } from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { orderApi } from "@/api/orderApi";
import { paymentApi } from "@/api/paymentApi";
import { useCouponDiscount } from "@/hooks/useCoupons";
import { STAMP_REWARD_DISCOUNT } from "@/utils/constants";
import { useCart, type UseCartResult } from "@/hooks/useCart";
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
  /** 서버가 같은 키로 이미 다른 내용의 주문을 받았다고 거절했는지. 그 주문이 남아 있으니 내역을 먼저 보게 한다 */
  isKeyReused: boolean;
  completedOrderId: string | null;
  completedTotal: number | null;
  goToHome: () => void;
  viewTracking: () => void;
  viewHistory: () => void;
}

/** 결제하기(F-03) 흐름: 재검증 -> 주문 생성(멱등) -> 결제 승인 -> 완료 */
export function useCheckout(): UseCheckoutResult {
  const router = useRouter();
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

      const confirmation = await paymentApi.confirm({
        orderId: order.orderId,
        // PG SDK 연동 전이라 결제 키는 화면에서 만든다. 백엔드는 금액 일치만 확인해 결제 기록을 남긴다.
        paymentKey: `pending-pg-${crypto.randomUUID()}`,
        amount: order.totalAmount,
      });

      return { order, confirmation };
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
      // 다른 주문에 쓰인 키라고 거절됐을 때만 버린다. 같은 키로는 몇 번을 다시 보내도 거절되기 때문이다.
      if (isKeyReusedError(error)) attemptRef.current = null;
      setStep("review");
    },
  });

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
    isKeyReused: isKeyReusedError(checkoutMutation.error),
    completedOrderId,
    completedTotal,
    goToHome: () => router.push("/"),
    viewTracking: () => router.push(completedOrderId ? `/orders/${completedOrderId}/track` : "/"),
    viewHistory: () => router.push("/orders/history"),
  };
}

function isKeyReusedError(error: unknown): boolean {
  return error instanceof ApiError && error.code === "IDEMPOTENCY_KEY_REUSED";
}
