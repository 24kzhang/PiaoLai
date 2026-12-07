package com.zys.limit;

import com.zys.dto.Result;
import com.zys.dto.UserDTO;
import com.zys.utils.UserHolder;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Aspect
@Component
public class RateLimitAspect {
    private static final int TOO_MANY_REQUESTS = 429;
    private static final DefaultRedisScript<Long> SLIDING_WINDOW = new DefaultRedisScript<>();

    static {
        SLIDING_WINDOW.setLocation(new ClassPathResource("rate.lua"));
        SLIDING_WINDOW.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final HttpServletRequest request;
    private final HttpServletResponse response;

    public RateLimitAspect(StringRedisTemplate redis, HttpServletRequest request, HttpServletResponse response) {
        this.redis = redis;
        this.request = request;
        this.response = response;
    }

    @Around(value = "@annotation(limit)", argNames = "joinPoint,limit")
    public Object check(ProceedingJoinPoint joinPoint, RateLimit limit) throws Throwable {
        MethodSignature method = (MethodSignature) joinPoint.getSignature();
        // 同一接口的所有维度使用相同的 Redis 哈希标签。
        String prefix = "rate:{" + method.getDeclaringTypeName() + "." + method.getName() + "}:";
        List<String> keys = new ArrayList<>(3);
        List<String> args = new ArrayList<>(5);
        args.add(Long.toString(limit.windowSeconds() * 1000L));
        args.add(UUID.randomUUID().toString());
        addScope(keys, args, prefix + "global", limit.global());
        if (limit.ip() > 0) {
            addScope(keys, args, prefix + "ip:" + clientIp(), limit.ip());
        }
        UserDTO user = UserHolder.getUser();
        if (user != null && user.getId() != null) {
            addScope(keys, args, prefix + "user:" + user.getId(), limit.user());
        }
        if (!keys.isEmpty() && Long.valueOf(0L).equals(redis.execute(SLIDING_WINDOW, keys, args.toArray()))) {
            response.setStatus(TOO_MANY_REQUESTS);
            return Result.fail("请求过于频繁，请稍后重试");
        }
        return joinPoint.proceed();
    }

    private void addScope(List<String> keys, List<String> args, String key, int maxRequests) {
        if (maxRequests > 0) {
            keys.add(key);
            args.add(Integer.toString(maxRequests));
        }
    }

    private String clientIp() {
        String peer = request.getRemoteAddr();
        // 本机 Nginx 会用客户端地址覆盖这个请求头。
        if ("127.0.0.1".equals(peer) || "::1".equals(peer) || "0:0:0:0:0:0:0:1".equals(peer)) {
            String forwarded = request.getHeader("X-Real-IP");
            if (StringUtils.hasText(forwarded)) {
                return forwarded;
            }
        }
        return peer;
    }
}
