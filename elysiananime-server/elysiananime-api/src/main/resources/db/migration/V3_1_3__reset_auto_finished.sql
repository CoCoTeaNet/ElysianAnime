-- 3.1.3 清理旧版本自动置位的「已看完」：
-- 3.1.0 ~ 3.1.1 播放完当前最后一集时曾自动把 read_status 置 1，3.1.2 起已改为只允许手动标记。
-- 自动置位留下的数据特征：最近观看集（last_episode_key）的进度行 is_completed = 1 且 watched_ms > 0；
-- 手动标记会清零该作品所有进度行的 watched_ms，不会被误伤。
UPDATE ani_user_opus auo
JOIN ani_user_opus_progress p
  ON p.user_id = auo.user_id
 AND p.opus_id = auo.opus_id
 AND p.episode_key = auo.last_episode_key
 AND p.is_deleted = 0
SET auo.read_status = 2
WHERE auo.read_status = 1
  AND auo.is_deleted = 0
  AND p.is_completed = 1
  AND p.watched_ms > 0;
