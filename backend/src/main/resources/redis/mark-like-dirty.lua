-- 标记视频需要汇总计数。score = 最早可汇总时间（now + 延迟）。
-- NX 保证已排定的到期时间不会被后续点赞推后，否则热点视频会一直被推迟（饥饿）。
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
redis.call('ZADD', KEYS[1], 'NX', now + tonumber(ARGV[2]), ARGV[1])
return 1
