-- 주문 목록을 나눠 읽는 조회용 인덱스(docs/order-list-paging.md).
-- V6은 일 정산(PR #57)이 쓴다. Flyway는 번호 순서로 적용하므로 V6이 먼저 병합돼야 한다.

-- 내 주문 내역: WHERE member_id = ? AND id < ? ORDER BY id DESC
CREATE INDEX idx_orders_member_id ON orders (member_id, id);

-- 목록 한 쪽의 주문 항목: WHERE order_id IN (...)
CREATE INDEX idx_order_item_order_id ON order_item (order_id);
