-- 审计总览 summary()：WHERE household_id = ? AND created_at >= ? ORDER BY id DESC LIMIT 1000
-- 最左列做家庭等值、第二列做时间范围裁剪，避免每次进审计页全表扫描。
-- 保持裸 CREATE INDEX（不使用 ALGORITHM/LOCK 子句），兼容本地 H2 测试。
CREATE INDEX idx_archive_log_household_created ON archive_access_log (household_id, created_at);
