-- 금액이 넘쳐 음수나 틀린 값이 저장되는 것을 DB에서도 막는다(docs/adr/0016).
-- NOT VALID: 이미 있는 행은 검사하지 않으므로 틀린 옛 행이 있어도 마이그레이션이 실패하지 않는다. 새로 쓰는 행만 검사한다.
-- 수량 상한(99개)은 바뀔 수 있는 영업 규칙이라 애플리케이션에만 둔다.
ALTER TABLE order_item ADD CONSTRAINT ck_order_item_amount
    CHECK (quantity >= 1 AND price >= 0 AND total_price = price::BIGINT * quantity) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_total_price CHECK (total_price >= 0) NOT VALID;
