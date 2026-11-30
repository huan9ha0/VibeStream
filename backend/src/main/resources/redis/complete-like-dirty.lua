-- 汇总成功后释放租约。若租约已过期被看门狗放回 pending，
-- 这里的 ZREM 是空操作，不会影响那条重新排队的记录（最多重复汇总一次，增量已清零，无害）。
--
-- KEYS[1] = processing, ARGV[1] = videoId
return redis.call('ZREM', KEYS[1], ARGV[1])
