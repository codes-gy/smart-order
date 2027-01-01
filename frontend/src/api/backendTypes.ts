/**
 * 백엔드 응답 원형(DTO) 중 프론트 화면 타입과 모양이 다른 것만 모아 둔다.
 * 화면 타입으로 바꾸는 일은 mappers.ts가 한다. (모양이 같은 응답은 화면 타입을 그대로 쓴다.)
 */
import type { PackagingType } from "@/types/cart.types";
import type { CancelReason, OrderStatus } from "@/types/order.types";

/** GET /stores/{storeId}/categories — backend CategoryDto.CategoryResponse */
export interface BackendCategory {
  id: number;
  storeId: number;
  name: string;
  order: number;
}

export type BackendMenuStatus = "ON_SALE" | "SOLD_OUT" | "HIDDEN";

/** GET /menus?categoryId= — backend MenuDto.MenuResponse */
export interface BackendMenu {
  id: number;
  categoryId: number;
  name: string;
  price: number;
  description: string | null;
  imageUrl: string | null;
  status: BackendMenuStatus;
  isPopular: boolean;
  displayOrder: number;
  optionGroups: {
    id: number;
    name: string;
    type: "single" | "multiple";
    required: boolean;
    choices: { id: number; label: string; priceDelta: number; isSoldOut: boolean }[];
  }[];
}

/** GET /orders/{orderId}, PATCH /orders/{orderId}/status — backend OrderDto.OrderResponse */
export interface BackendOrder {
  id: string;
  storeId: string;
  totalPrice: number;
  status: OrderStatus;
  packagingType: PackagingType;
  couponId: string | null;
  useStamp: boolean;
  /** 결제 기한. 결제되지 않은 주문에만 있다 */
  paymentExpiresAt: string | null;
  cancelReason: CancelReason | null;
  createdAt: string;
  updatedAt: string;
}
