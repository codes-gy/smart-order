"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { Header } from "@/components/ui/layout/Header";
import { StickyTabs, type StickyTabItem } from "@/components/ui/StickyTabs";
import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { Skeleton } from "@/components/ui/Skeleton";
import { ErrorAlert } from "@/components/ui/ErrorAlert";
import { EmptyState } from "@/components/ui/EmptyState";
import { IconReceipt } from "@/components/ui/icons";
import { ConnectionStatusBadge } from "@/components/order/ConnectionStatusBadge";
import { OrderQueueCard } from "@/components/store-admin/OrderQueueCard";
import { MenuSoldOutRow } from "@/components/store-admin/MenuSoldOutRow";
import { StoreOpenSwitch } from "@/components/store-admin/StoreOpenSwitch";
import { useNewOrderAlert } from "@/hooks/useNewOrderAlert";
import { usePushNotificationPermission } from "@/hooks/usePushNotificationPermission";
import { useStoreAdminOrders } from "@/hooks/useStoreAdminOrders";
import { useStoreAdminMenu } from "@/hooks/useStoreAdminMenu";
import { authApi } from "@/api/authApi";
import { useAuthStore } from "@/stores/authStore";

type DashboardTab = "orders" | "menu";

const TABS: StickyTabItem[] = [
  { id: "orders", label: "주문" },
  { id: "menu", label: "메뉴" },
];

/** 매장 관리자 대시보드(F-05) 페이지 조립: 실시간 주문 큐 처리 + 메뉴 품절 토글 */
export function StoreAdminDashboardRouter() {
  const router = useRouter();
  const storeSession = useAuthStore((state) => state.storeSession);
  const clearStoreSession = useAuthStore((state) => state.clearStoreSession);
  const [tab, setTab] = useState<DashboardTab>("orders");

  // 매장 세션이 없으면 조회하지 않는다(각 훅이 storeId가 비면 비활성화).
  const storeId = storeSession?.storeId ?? "";
  const orders = useStoreAdminOrders(storeId);
  const menu = useStoreAdminMenu(storeId);
  const push = usePushNotificationPermission();
  useNewOrderAlert(orders.latestOrders, push.permission);

  const handleLogout = async () => {
    try {
      // 서버에서 이 매장의 기존 토큰을 끊는다. 실패해도(네트워크·만료) 이 기기에서는 세션을 지우고 로그인 화면으로 보낸다.
      await authApi.storeLogout();
    } catch {
      // 무시: 아래에서 로컬 세션을 지운다.
    } finally {
      clearStoreSession();
      router.push("/store-admin/login");
    }
  };

  return (
    <div className="flex min-h-screen flex-col">
      <Header
        title={storeSession?.storeName ?? "매장 관리자"}
        rightSlot={
          <Button type="button" variant="ghost" size="sm" onClick={handleLogout}>
            로그아웃
          </Button>
        }
      />

      <div className="flex items-center justify-between border-b border-border px-4 py-3">
        <StoreOpenSwitch storeId={storeId} />
        <ConnectionStatusBadge status={orders.connectionStatus} />
      </div>

      <StickyTabs
        items={TABS}
        value={tab}
        onChange={(id) => setTab(id as DashboardTab)}
        stickyOffsetClassName="top-14"
      />

      <main id="main-content" className="flex-1 space-y-3 p-4">
        {tab === "orders" && push.permission === "default" && (
          <Card className="flex items-center justify-between gap-3">
            <p className="text-sm text-foreground/70">다른 창을 보고 있어도 새 주문을 알려드려요</p>
            <Button type="button" size="sm" className="shrink-0" onClick={push.requestPermission}>
              알림 받기
            </Button>
          </Card>
        )}
        {tab === "orders" ? (
          orders.isPending ? (
            <div className="space-y-3">
              <Skeleton className="h-28 w-full" />
              <Skeleton className="h-28 w-full" />
            </div>
          ) : orders.isError ? (
            <ErrorAlert layout="page" onRetry={orders.refetch} />
          ) : orders.orders.length === 0 ? (
            <EmptyState
              icon={<IconReceipt className="h-10 w-10" />}
              title="진행 중인 주문이 없어요"
              description="새 주문이 들어오면 여기에 표시돼요."
            />
          ) : (
            <>
              {orders.orders.map((order) => (
                <OrderQueueCard
                  key={order.orderId}
                  order={order}
                  onAdvance={orders.advanceOrder}
                  onCancel={orders.cancelOrder}
                  isBusy={orders.isMutating}
                />
              ))}
              {orders.hasMore && (
                <Button
                  type="button"
                  variant="outline"
                  fullWidth
                  isLoading={orders.isLoadingMore}
                  loadingText="불러오는 중"
                  onClick={orders.loadMore}
                >
                  주문 더 보기
                </Button>
              )}
            </>
          )
        ) : menu.menuQuery.isPending ? (
          <div className="space-y-2">
            <Skeleton className="h-16 w-full" />
            <Skeleton className="h-16 w-full" />
          </div>
        ) : menu.menuQuery.isError ? (
          <ErrorAlert layout="page" onRetry={() => menu.menuQuery.refetch()} />
        ) : (menu.menuQuery.data?.items.length ?? 0) === 0 ? (
          <EmptyState title="등록된 메뉴가 없어요" />
        ) : (
          menu.menuQuery.data?.items.map((item) => (
            <MenuSoldOutRow key={item.id} item={item} onToggle={menu.toggleSoldOut} disabled={menu.isToggling} />
          ))
        )}
      </main>
    </div>
  );
}
