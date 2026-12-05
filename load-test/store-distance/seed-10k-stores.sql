TRUNCATE store RESTART IDENTITY CASCADE;
SELECT setseed(0.42);
-- 10,000개: 60%는 서울·수도권(37.40~37.70, 126.80~127.20), 40%는 남한 전역(34.5~38.0, 126.3~129.4)
INSERT INTO store (name, address, phone, status, business_number, latitude, longitude,
                   estimated_preparation_minutes, is_auto_accept, open_time, close_time, description, created_at, updated_at)
SELECT 'bench-' || g, '주소', '02-0000-0000', 'OPEN', 'BN-' || g,
       CASE WHEN g <= 6000 THEN 37.40 + random() * 0.30 ELSE 34.5 + random() * 3.5 END,
       CASE WHEN g <= 6000 THEN 126.80 + random() * 0.40 ELSE 126.3 + random() * 3.1 END,
       10, false, '09:00', '22:00', '', now(), now()
FROM generate_series(1, 10000) g;
ANALYZE store;
SELECT count(*) FROM store;
