"use client";

import { useInfiniteQuery } from "@tanstack/react-query";
import { Header } from "@/components/ui/layout/Header";
import { BottomNav } from "@/components/ui/layout/BottomNav";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { ErrorAlert } from "@/components/ui/ErrorAlert";
import { EmptyState } from "@/components/ui/EmptyState";
import { IconReceipt } from "@/components/ui/icons";
import { OrderHistoryListItem } from "@/components/order/OrderHistoryListItem";
import { orderApi } from "@/api/orderApi";

/** 주문 내역 페이지 조립. 진행 중인 주문은 실시간 추적(F-04) 페이지로 이어진다 */
export function OrderHistoryRouter() {
  const historyQuery = useInfiniteQuery({
    queryKey: ["orders", "history"],
    queryFn: ({ pageParam }) => orderApi.history({ cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.meta.nextCursor ?? undefined,
  });
  const orders = historyQuery.data?.pages.flatMap((page) => page.result) ?? [];

  return (
    <div className="flex min-h-screen flex-col">
      <Header title="주문내역" />
      <main id="main-content" className="flex-1 pb-20">
        {historyQuery.isPending ? (
          <div className="space-y-3 p-4">
            <Skeleton className="h-24 w-full" />
            <Skeleton className="h-24 w-full" />
          </div>
        ) : historyQuery.isError ? (
          <ErrorAlert layout="page" onRetry={() => historyQuery.refetch()} />
        ) : orders.length === 0 ? (
          <EmptyState
            icon={<IconReceipt className="h-10 w-10" />}
            title="주문 내역이 없어요"
            description="첫 주문을 시작해보세요."
          />
        ) : (
          <div className="space-y-3 p-4">
            {orders.map((order) => (
              <OrderHistoryListItem key={order.orderId} order={order} />
            ))}
            {historyQuery.hasNextPage && (
              <Button
                type="button"
                variant="outline"
                fullWidth
                isLoading={historyQuery.isFetchingNextPage}
                loadingText="불러오는 중"
                onClick={() => historyQuery.fetchNextPage()}
              >
                이전 주문 더 보기
              </Button>
            )}
          </div>
        )}
      </main>
      <BottomNav />
    </div>
  );
}
