import { create } from "zustand";
import { persist } from "zustand/middleware";
import { CART_STORAGE_KEY, MAX_ITEM_QUANTITY, MAX_ORDER_ITEMS } from "@/utils/constants";
import type { CartLineItem, PackagingType } from "@/types/cart.types";

/** 담기에서 걸린 상한. quantity: 한 항목 수량을 상한으로 맞췄다, items: 항목이 꽉 차 담지 않았다 */
export type CartLimit = "quantity" | "items";

interface CartState {
  items: CartLineItem[];
  packagingType: PackagingType;
  couponId: string | null;
  useStamp: boolean;
  /** 상한에 걸리면 어느 상한인지, 아니면 null을 돌려준다 */
  addItem: (item: CartLineItem) => CartLimit | null;
  removeItem: (lineId: string) => void;
  setQuantity: (lineId: string, quantity: number) => void;
  setPackagingType: (packagingType: PackagingType) => void;
  setCouponId: (couponId: string | null) => void;
  setUseStamp: (useStamp: boolean) => void;
  clear: () => void;
}

const clampQuantity = (line: CartLineItem): CartLineItem =>
  line.quantity > MAX_ITEM_QUANTITY ? { ...line, quantity: MAX_ITEM_QUANTITY } : line;

/** 저장해 둔 장바구니를 불러온다. 상한이 생기기 전에 저장된 수량은 서버가 거절하므로 상한에 맞춘다 */
export function restoreCart(saved: unknown, current: CartState): CartState {
  const restored = { ...current, ...(saved as Partial<CartState> | undefined) };
  return { ...restored, items: restored.items.map(clampQuantity) };
}

/**
 * 장바구니(F-03) 상태. 한 번에 한 매장 주문만 지원하는 PRD 규칙에 따라,
 * 다른 매장의 메뉴를 담으면 기존 내역을 비우고 새로 시작한다.
 */
export const useCartStore = create<CartState>()(
  persist(
    (set, get) => ({
      items: [],
      packagingType: "TAKE_OUT",
      couponId: null,
      useStamp: false,

      addItem: (item) => {
        const state = get();
        const isDifferentStore = state.items.length > 0 && state.items[0].storeId !== item.storeId;
        const baseItems = isDifferentStore ? [] : state.items;
        const existing = baseItems.find((line) => line.lineId === item.lineId);
        if (!existing && baseItems.length >= MAX_ORDER_ITEMS) return "items";

        const merged = existing ? { ...existing, quantity: existing.quantity + item.quantity } : item;
        const added = clampQuantity(merged);
        set({
          items: existing
            ? baseItems.map((line) => (line.lineId === item.lineId ? added : line))
            : [...baseItems, added],
          couponId: isDifferentStore ? null : state.couponId,
          useStamp: isDifferentStore ? false : state.useStamp,
        });
        return added.quantity < merged.quantity ? "quantity" : null;
      },

      removeItem: (lineId) =>
        set((state) => ({ items: state.items.filter((line) => line.lineId !== lineId) })),

      setQuantity: (lineId, quantity) =>
        set((state) => ({
          items:
            quantity <= 0
              ? state.items.filter((line) => line.lineId !== lineId)
              : state.items.map((line) => (line.lineId === lineId ? clampQuantity({ ...line, quantity }) : line)),
        })),

      setPackagingType: (packagingType) => set({ packagingType }),
      setCouponId: (couponId) => set({ couponId }),
      setUseStamp: (useStamp) => set({ useStamp }),
      clear: () => set({ items: [], couponId: null, useStamp: false }),
    }),
    {
      name: CART_STORAGE_KEY,
      merge: restoreCart,
    },
  ),
);
