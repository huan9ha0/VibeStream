-- Bind operation and allocate its version in ONE atomic operation across all instances.
-- Snowflake is only a lower-bound seed for compatibility with previously stored versions.
-- Compare decimal strings: Lua doubles cannot exactly represent Java long values.
--
-- ARGV[1] binding prefix (userId:videoId:liked:)
-- ARGV[2] snowflake seed
-- ARGV[3] binding TTL in seconds (client retry window)
local existing = redis.call('GET', KEYS[1])
if existing then
    -- 命中时续期：窗口从「最近一次尝试」算起，避免边界上的重试突然失效。
    redis.call('EXPIRE', KEYS[1], ARGV[3])
    return existing
end
local previous = redis.call('GET', KEYS[2])
local seed = ARGV[2]
if not previous or #previous < #seed or (#previous == #seed and previous < seed) then
    redis.call('SET', KEYS[2], seed)
end
redis.call('INCR', KEYS[2])
local binding = ARGV[1] .. redis.call('GET', KEYS[2])
-- 绑定必须有界：过期后同一个 operationId 视为新动作（客户端重试窗口已过）。
redis.call('SET', KEYS[1], binding, 'EX', ARGV[3])
return binding
