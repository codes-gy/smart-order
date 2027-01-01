"use client";

import { useEffect, useState } from "react";
import { useToast } from "@/hooks/useToast";
import type { OrderHistoryItem } from "@/types/order.types";
import { createNewOrderDetector } from "@/utils/newOrders";
import { playNewOrderSound } from "@/utils/sound";
import { vibrate } from "@/utils/vibration";

const TOAST_DURATION_MS = 10_000;

/** 매장 큐에 새 주문이 나타나면 소리, 진동, 토스트로 알린다. 다른 창을 보고 있으면 브라우저 알림도 띄운다 */
export function useNewOrderAlert(
  latestOrders: OrderHistoryItem[] | undefined,
  notificationPermission: NotificationPermission | "unsupported",
): void {
  const { show } = useToast();
  const [detectNewOrders] = useState(createNewOrderDetector);

  useEffect(() => {
    const newOrders = latestOrders ? detectNewOrders(latestOrders) : [];
    if (newOrders.length === 0) return;

    const title = newOrders.length === 1 ? "새 주문이 들어왔어요" : `새 주문 ${newOrders.length}건이 들어왔어요`;
    const description = newOrders.map((order) => order.itemsSummary).join(", ");
    playNewOrderSound();
    vibrate([200, 100, 200]);
    show({ title, description, variant: "info", duration: TOAST_DURATION_MS });
    if (notificationPermission === "granted" && document.hidden) {
      new Notification(title, { body: description });
    }
  }, [latestOrders, notificationPermission, detectNewOrders, show]);
}
