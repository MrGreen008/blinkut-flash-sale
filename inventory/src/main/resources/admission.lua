-- Keys: global/user/product counters, product queue, global queue.
-- Args: user, queue member, global/user/product limits, product/global queue caps, expiry ms.
local t = redis.call('TIME')
local now = tonumber(t[1])*1000 + math.floor(tonumber(t[2])/1000)
local ttl = tonumber(ARGV[8])
redis.call('ZREMRANGEBYSCORE', KEYS[4], '-inf', now)
redis.call('ZREMRANGEBYSCORE', KEYS[5], '-inf', now)
local head = redis.call('ZRANGE', KEYS[4], 0, 0)[1]
local capacity = true
for i=1,3 do
  if tonumber(redis.call('GET', KEYS[i]) or '0') >= tonumber(ARGV[i+2]) then
    capacity = false
  end
end
if capacity and (not head or head == ARGV[1]) then
  for i=1,3 do
    if redis.call('INCR', KEYS[i]) == 1 then redis.call('PEXPIRE', KEYS[i], 1000) end
  end
  redis.call('ZREM', KEYS[4], ARGV[1])
  redis.call('ZREM', KEYS[5], ARGV[2])
  return {1, redis.call('ZCARD', KEYS[5])}
end
if not redis.call('ZSCORE', KEYS[4], ARGV[1]) then
  if redis.call('ZCARD', KEYS[4]) >= tonumber(ARGV[6]) or redis.call('ZCARD', KEYS[5]) >= tonumber(ARGV[7]) then
    return {0, redis.call('ZCARD', KEYS[5])}
  end
  redis.call('ZADD', KEYS[4], now+ttl, ARGV[1])
  redis.call('ZADD', KEYS[5], now+ttl, ARGV[2])
  redis.call('PEXPIRE', KEYS[4], ttl+1000)
  redis.call('PEXPIRE', KEYS[5], ttl+1000)
end
return {0, redis.call('ZCARD', KEYS[5])}
