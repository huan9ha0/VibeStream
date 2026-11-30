-- 原子领取：从「待汇总」移到「处理中」，并写上一个租约截止时间。
--
-- 为什么要移动到第二个 ZSET 而不是直接删除：worker 在汇总前崩溃时，
-- 成员仍然留在 processing 里，看门狗可以按租约把它放回 pending，不会永久丢失。
--
-- KEYS[1] = pending, KEYS[2] = processing
-- ARGV[1] = 批量, ARGV[2] = 租约毫秒
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local items = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', now, 'LIMIT', 0, tonumber(ARGV[1]))
if #items == 0 then
    return {}
end
local lease = now + tonumber(ARGV[2])
for _, id in ipairs(items) do
    redis.call('ZREM', KEYS[1], id)
    redis.call('ZADD', KEYS[2], lease, id)
end
return items
