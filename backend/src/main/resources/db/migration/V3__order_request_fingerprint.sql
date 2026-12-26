-- 주문 요청 내용의 지문(docs/adr/0015). 같은 멱등성 키로 다른 내용이 오면 거절하는 데 쓴다.
-- 기존 주문은 요청 원문이 없어 채우지 않는다(NULL이면 비교하지 않고 기존 주문을 돌려준다).
ALTER TABLE orders ADD COLUMN request_fingerprint VARCHAR(64);
