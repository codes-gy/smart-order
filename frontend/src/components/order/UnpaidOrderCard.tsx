"use client";

import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { ErrorAlert } from "@/components/ui/ErrorAlert";
import { Skeleton } from "@/components/ui/Skeleton";
import { useUnpaidOrder } from "@/hooks/useUnpaidOrder";
import { ApiError } from "@/types/common.types";

export interface UnpaidOrderCardProps {
  orderId: string;
  /** 결제나 취소를 시도한 뒤 주문 상태를 다시 읽는다 */
  onChanged: () => Promise<void>;
}

/** 결제 대기 주문 안내: 결제 기한과 금액을 보여 주고 이어서 결제하거나 취소하게 한다 */
export function UnpaidOrderCard({ orderId, onChanged }: UnpaidOrderCardProps) {
  const { orderQuery, payMutation, cancelMutation } = useUnpaidOrder(orderId, onChanged);

  if (orderQuery.isPending) return <Skeleton className="h-48 w-full" />;
  if (orderQuery.isError) return <ErrorAlert onRetry={() => orderQuery.refetch()} />;

  const { totalPrice, paymentExpiresAt } = orderQuery.data;
  const error = payMutation.error ?? cancelMutation.error;
  const isBusy = payMutation.isPending || cancelMutation.isPending;
  const deadline =
    paymentExpiresAt &&
    new Date(paymentExpiresAt).toLocaleTimeString("ko-KR", { hour: "2-digit", minute: "2-digit" });

  return (
    <Card className="space-y-4">
      <div className="space-y-1 text-center">
        <p className="font-semibold text-foreground">아직 결제되지 않은 주문이에요</p>
        {deadline && <p className="text-sm text-foreground/70">{deadline}까지 결제하지 않으면 자동으로 취소돼요.</p>}
        <p className="text-sm text-foreground/70">취소되면 사용한 쿠폰과 스탬프는 돌려드려요.</p>
      </div>
      {error && (
        <p role="alert" className="text-center text-sm text-danger">
          {error instanceof ApiError ? error.message : "처리하지 못했어요. 다시 시도해 주세요."}
        </p>
      )}
      <div className="flex gap-2">
        <Button
          type="button"
          variant="outline"
          disabled={isBusy}
          isLoading={cancelMutation.isPending}
          loadingText="취소 중"
          onClick={() => {
            payMutation.reset();
            cancelMutation.mutate();
          }}
        >
          주문 취소
        </Button>
        <Button
          type="button"
          className="flex-1"
          disabled={isBusy}
          isLoading={payMutation.isPending}
          loadingText="결제 중"
          onClick={() => {
            cancelMutation.reset();
            payMutation.mutate(totalPrice);
          }}
        >
          {totalPrice.toLocaleString()}원 결제하기
        </Button>
      </div>
    </Card>
  );
}
