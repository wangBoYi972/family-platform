-- 会话列表 visible()/list()：全部查询以 household_id 等值开头，并按 created_at DESC LIMIT 分页。
-- 联合索引同时覆盖过滤与排序，消除全表扫与 filesort。
-- im-svc 本地 profile 已 baseline 到 V3，本 V4 会被 Flyway 正常接管。
-- 保持裸 CREATE INDEX，兼容本地 H2 测试。
CREATE INDEX idx_conversation_household_created ON im_conversation (household_id, created_at);
