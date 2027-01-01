"use client";

import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { orderApi } from "@/api/orderApi";
import type { OrderHistoryItem } from "@/types/order.types";

/** 바쁜 시간에도 대개 한 쪽에 다 들어오는 건수 */
const PAGE_LIMIT = 50;

export interface UseStoreAdminOrdersResult {
  orders: OrderHistoryItem[];
  isPending: boolean;
  isError: boolean;
  refetch: () => void;
  hasMore: boolean;
  loadMore: () => void;
  isLoadingMore: boolean;
  advanceOrder: (orderId: string) => void;
  cancelOrder: (orderId: string) => void;
  isMutating: boolean;
}

/** 매장 관리자 대시보드(F-05)의 주문 큐 조회 + 상태 진행/취소. 4초 주기로 다시 불러온다 */
export function useStoreAdminOrders(storeId: string): UseStoreAdminOrdersResult {
  const queryClient = useQueryClient();
  const queryKey = ["store-admin", "orders", storeId];

  const ordersQuery = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => orderApi.storeQueue(storeId, { cursor: pageParam, limit: PAGE_LIMIT }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.meta.nextCursor ?? undefined,
    enabled: Boolean(storeId),
    refetchInterval: 4000,
  });
  const orders = ordersQuery.data?.pages.flatMap((page) => page.result) ?? [];

  const advanceMutation = useMutation({
    mutationFn: (orderId: string) => {
      const current = orders.find((order) => order.orderId === orderId)?.status ?? "PENDING";
      return orderApi.advance(orderId, current);
    },
    onSuccess: () => queryClient.invalidateQueries({ queryKey }),
  });

  const cancelMutation = useMutation({
    mutationFn: (orderId: string) => orderApi.cancel(orderId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey }),
  });

  return {
    orders,
    isPending: ordersQuery.isPending,
    isError: ordersQuery.isError,
    refetch: () => void ordersQuery.refetch(),
    hasMore: ordersQuery.hasNextPage,
    loadMore: () => void ordersQuery.fetchNextPage(),
    isLoadingMore: ordersQuery.isFetchingNextPage,
    advanceOrder: (orderId: string) => advanceMutation.mutate(orderId),
    cancelOrder: (orderId: string) => cancelMutation.mutate(orderId),
    isMutating: advanceMutation.isPending || cancelMutation.isPending,
  };
}
