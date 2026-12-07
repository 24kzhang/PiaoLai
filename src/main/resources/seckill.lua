local voucherId = ARGV[1]
local userId = ARGV[2]
local orderId = ARGV[3]

local stockKey = "seckill:stock:" .. voucherId
local orderKey = "seckill:order:" .. voucherId
local reservationKey = "seckill:reservation:" .. voucherId

if (tonumber(redis.call('GET', stockKey)) or 0) <= 0 then
    return 1
end
if redis.call('SISMEMBER', orderKey, userId) == 1 then
    return 2
end

redis.call('DECR', stockKey)
redis.call('SADD', orderKey, userId)
redis.call('HSET', reservationKey, userId, orderId)
redis.call('XADD', 'streams.order', '*', 'userId', userId, 'voucherId', voucherId, 'id', orderId, 'createTime', ARGV[4])
return 0
