"use client";

import { useEffect, useState } from "react";
import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { orderApi } from "@/api/orderApi";
import { watchStoreOrders } from "@/api/storeOrderStream";
import type { ConnectionStatus } from "@/types/common.types";
import type { OrderHistoryItem } from "@/types/order.types";

/** 바쁜 시간에도 대개 한 쪽에 다 들어오는 건수 */
const PAGE_LIMIT = 50;

/** 실시간 연결이 끊겨 있을 때와 연결돼 있을 때 목록을 다시 읽는 주기(ms) */
const POLL_DISCONNECTED_MS = 4_000;
const POLL_CONNECTED_MS = 30_000;

export interface UseStoreAdminOrdersResult {
  orders: OrderHistoryItem[];
  /** 가장 최근 주문이 담긴 첫 쪽. 새 주문을 찾을 때 쓴다 */
  latestOrders: OrderHistoryItem[] | undefined;
  connectionStatus: ConnectionStatus;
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

/**
 * 매장 관리자 대시보드(F-05)의 주문 큐 조회 + 상태 진행/취소. 실시간 구독으로 변화를 받으면 목록을 다시 읽는다.
 * 연결돼 있어도 놓친 이벤트에 대비해 30초마다, 끊겨 있으면 4초마다 읽는다.
 */
export function useStoreAdminOrders(storeId: string): UseStoreAdminOrdersResult {
  const queryClient = useQueryClient();
  const queryKey = ["store-admin", "orders", storeId];
  const [connectionStatus, setConnectionStatus] = useState<ConnectionStatus>("connecting");

  useEffect(() => {
    if (!storeId) return;
    return watchStoreOrders(storeId, {
      onChange: () => void queryClient.invalidateQueries({ queryKey: ["store-admin", "orders", storeId] }),
      onStatus: setConnectionStatus,
    });
  }, [storeId, queryClient]);

  const ordersQuery = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => orderApi.storeQueue(storeId, { cursor: pageParam, limit: PAGE_LIMIT }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.meta.nextCursor ?? undefined,
    enabled: Boolean(storeId),
    refetchInterval: connectionStatus === "open" ? POLL_CONNECTED_MS : POLL_DISCONNECTED_MS,
    // 다른 창을 보고 있어도 새 주문을 알려야 한다.
    refetchIntervalInBackground: true,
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
    latestOrders: ordersQuery.data?.pages[0]?.result,
    connectionStatus,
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
