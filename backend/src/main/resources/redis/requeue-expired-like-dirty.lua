-- 看门狗：把租约已过期的成员从「处理中」放回「待汇总」。
-- 说明 worker 进程在汇总完成前崩溃或卡死，需要重试。
--
-- KEYS[1] = processing, KEYS[2] = pending
-- ARGV[1] = 批量, ARGV[2] = 重新入队后的延迟毫秒
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local items = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', now, 'LIMIT', 0, tonumber(ARGV[1]))
if #items == 0 then
    return 0
end
local due = now + tonumber(ARGV[2])
for _, id in ipairs(items) do
    redis.call('ZREM', KEYS[1], id)
    -- NX：若该视频已被重新标记为待汇总，保留它原本（更早）的到期时间。
    redis.call('ZADD', KEYS[2], 'NX', due, id)
end
return #items
