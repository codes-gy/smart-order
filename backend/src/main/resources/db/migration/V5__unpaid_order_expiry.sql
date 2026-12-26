-- 결제 대기 주문의 결제 기한(docs/adr/0017). 값이 있으면 아직 결제되지 않은 주문이라 매장에 보이지 않는다.
-- 이미 있는 주문은 건드리지 않는다. NULL이라 지금처럼 매장에 보이고 만료 대상도 아니다.
ALTER TABLE orders ADD COLUMN payment_expires_at TIMESTAMP;

-- 만료 스케줄러: WHERE status = 'PAYMENT_PENDING' AND payment_expires_at <= now
CREATE INDEX idx_orders_payment_overdue ON orders (payment_expires_at) WHERE status = 'PAYMENT_PENDING';
