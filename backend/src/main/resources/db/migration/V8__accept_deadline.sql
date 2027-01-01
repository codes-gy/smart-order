-- 매장이 주문을 받아야 하는 기한과 취소 이유(docs/adr/0019).
-- 이미 있는 주문은 건드리지 않는다. 기한이 NULL이라 자동으로 취소되지 않는다.
ALTER TABLE orders ADD COLUMN accept_expires_at TIMESTAMP;
ALTER TABLE orders ADD COLUMN cancel_reason VARCHAR(20);

-- 자동 취소 스케줄러: WHERE status = 'PENDING' AND accept_expires_at <= now
CREATE INDEX idx_orders_accept_overdue ON orders (accept_expires_at) WHERE status = 'PENDING';
