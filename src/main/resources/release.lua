local voucherId = ARGV[1]
local userId = ARGV[2]
local orderId = ARGV[3]
local orderKey = "seckill:order:" .. voucherId
local reservationKey = "seckill:reservation:" .. voucherId
local stockKey = "seckill:stock:" .. voucherId
local currentOrder = redis.call('HGET', reservationKey, userId)

-- 旧订单只记录在集合中。已有新订单时，旧订单的重试不会释放新预留。
if currentOrder and currentOrder ~= orderId then
    return 0
end
local removed = redis.call('SREM', orderKey, userId)
redis.call('HDEL', reservationKey, userId)
if removed == 1 and redis.call('EXISTS', stockKey) == 1 then
    redis.call('INCR', stockKey)
end
return removed
