-- 3.1.2 首页列表索引：首页固定按 is_deleted = 0（可能再叠加 has_resource = 1）过滤，再按
-- coalesce(last_read_time, create_time) 排序，三列都没有索引时每次都要全表扫 + filesort。
-- 复合索引让过滤走索引、排序尽量少回表排序。
ALTER TABLE `ani_opus` ADD INDEX `ani_opus_idx_3` (`is_deleted`, `has_resource`, `create_time`);
