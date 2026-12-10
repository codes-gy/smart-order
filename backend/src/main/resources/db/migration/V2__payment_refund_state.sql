-- 주문 취소 환불 상태(docs/adr/0012). 기존 결제는 모두 승인 상태로 시작한다.
ALTER TABLE payment ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'APPROVED';
ALTER TABLE payment ADD COLUMN refund_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE payment ADD COLUMN last_refund_error VARCHAR(500);
ALTER TABLE payment ADD COLUMN refunded_at TIMESTAMP;
ALTER TABLE payment ADD COLUMN next_refund_attempt_at TIMESTAMP;

-- 재시도 스케줄러: WHERE status IN (...) AND next_refund_attempt_at <= now
CREATE INDEX idx_payment_refund_due ON payment (status, next_refund_attempt_at);
