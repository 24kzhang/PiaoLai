package com.zys.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zys.dto.RecFilter;
import com.zys.dto.RecItem;
import com.zys.dto.RecSignal;
import com.zys.dto.Result;
import com.zys.mapper.RecMapper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RecService {
    private static final String PROFILE_KEY = "rec:profile:";
    private static final Duration PROFILE_TTL = Duration.ofMinutes(2);
    private final RecMapper mapper;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public Result recommend(Long userId, RecFilter filter) {
        String error = validate(filter);
        if (error != null) {
            return Result.fail(error);
        }
        LocalDateTime now = LocalDateTime.now();
        filter.setNow(now);
        filter.setHotSince(now.minusDays(14));
        filter.setUserId(userId);
        filter.setCity(normalizeCity(filter.getCity()));

        Profile profile = userId == null ? new Profile() : profile(userId, now);
        List<String> categories = strongest(profile.getCategories());
        List<Long> shops = strongest(profile.getShops());
        int take = filter.getLimit() * 3;
        Map<Long, RecItem> pool = new LinkedHashMap<>();

        recall(pool, mapper.candidates(filter, "hot", categories, shops, take), "近期热销");
        recall(pool, mapper.candidates(filter, "fresh", categories, shops, take), "近期上架");
        if (!categories.isEmpty() || !shops.isEmpty()) {
            recall(pool, mapper.candidates(filter, "interest", categories, shops, take), "符合兴趣");
        }
        if (filter.getLng() != null) {
            recall(pool, mapper.candidates(filter, "near", categories, shops, take), "附近场次");
        }

        List<RecItem> ranked = new ArrayList<>(pool.values());
        for (RecItem item : ranked) {
            double category = profile.getCategories().getOrDefault(item.getCategory(), 0.0);
            double shop = profile.getShops().getOrDefault(item.getShopId(), 0.0);
            double distance = item.getDistanceKm() == null ? 0 : 3 / (1 + item.getDistanceKm() / 10);
            double freshness = item.getListedAt() == null ? 0 : decay(item.getListedAt(), now, 7);
            item.setScore(2.5 * Math.log1p(category) + 2 * Math.log1p(shop)
                    + 2 * Math.log1p(item.getSales()) + 2 * freshness + distance);
        }
        ranked.sort(Comparator.comparingDouble(RecItem::getScore).reversed());
        return Result.ok(diversify(ranked, filter.getLimit()));
    }

    public Result recordTicketSignal(long userId, Long voucherId, String action) {
        if (voucherId == null || voucherId <= 0 || !("view".equals(action) || "favorite".equals(action))) {
            return Result.fail("请传入有效票档和互动类型");
        }
        if (!mapper.ticketExists(voucherId)) {
            return Result.fail("票档不存在");
        }
        mapper.saveTicketSignal(userId, voucherId, action, LocalDateTime.now());
        invalidate(userId);
        return Result.ok();
    }

    public void recordBlogLike(long userId, long blogId, boolean added) {
        try {
            if (added) {
                mapper.saveBlogLike(userId, blogId, LocalDateTime.now());
            } else {
                mapper.removeBlogLike(userId, blogId);
            }
            invalidate(userId);
        } catch (DataAccessException error) {
            log.debug("推荐记录写入失败", error);
        }
    }

    public void invalidate(long userId) {
        try {
            redis.delete(PROFILE_KEY + userId);
        } catch (DataAccessException error) {
            log.debug("推荐画像缓存暂不可用", error);
        }
    }

    private Profile profile(long userId, LocalDateTime now) {
        String key = PROFILE_KEY + userId;
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return json.readValue(cached, Profile.class);
            }
        } catch (JsonProcessingException | DataAccessException error) {
            log.debug("读取推荐画像失败", error);
        }

        LocalDateTime since = now.minusDays(90);
        List<RecSignal> signals = new ArrayList<>(mapper.purchases(userId, since));
        signals.addAll(mapper.ticketSignals(userId, since));
        signals.addAll(mapper.blogSignals(userId, since));
        Profile profile = new Profile();
        for (RecSignal signal : signals) {
            double weight = signal.getWeight() * decay(signal.getHappenedAt(), now, 14);
            if (signal.getCategory() != null) {
                profile.getCategories().merge(signal.getCategory(), weight, Double::sum);
            }
            profile.getShops().merge(signal.getShopId(), weight, Double::sum);
        }
        try {
            redis.opsForValue().set(key, json.writeValueAsString(profile), PROFILE_TTL);
        } catch (JsonProcessingException | DataAccessException error) {
            log.debug("写入推荐画像失败", error);
        }
        return profile;
    }

    private double decay(LocalDateTime happenedAt, LocalDateTime now, int halfLifeDays) {
        double age = Math.max(0, Duration.between(happenedAt, now).getSeconds());
        return Math.pow(0.5, age / Duration.ofDays(halfLifeDays).getSeconds());
    }

    private <T> List<T> strongest(Map<T, Double> affinities) {
        return affinities.entrySet().stream()
                .sorted(Map.Entry.<T, Double>comparingByValue().reversed())
                .limit(4)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    private void recall(Map<Long, RecItem> pool, List<RecItem> items, String reason) {
        for (RecItem item : items) {
            pool.computeIfAbsent(item.getVoucherId(), id -> item).getReasons().add(reason);
        }
    }

    private List<RecItem> diversify(List<RecItem> ranked, int limit) {
        Set<String> eventKeys = new HashSet<>();
        List<RecItem> remaining = ranked.stream()
                .filter(item -> eventKeys.add(eventKey(item)))
                .collect(Collectors.toList());
        List<RecItem> result = new ArrayList<>();
        Map<String, Integer> categoryCount = new HashMap<>();
        while (result.size() < limit && !remaining.isEmpty()) {
            RecItem previous = result.isEmpty() ? null : result.get(result.size() - 1);
            RecItem next = Collections.max(remaining, Comparator.comparingDouble(item -> item.getScore()
                    - 0.8 * categoryCount.getOrDefault(item.getCategory(), 0)
                    - (previous != null && previous.getCategory().equals(item.getCategory()) ? 1.5 : 0)
                    - (previous != null && previous.getShopId().equals(item.getShopId()) ? 2 : 0)));
            result.add(next);
            remaining.remove(next);
            categoryCount.merge(next.getCategory(), 1, Integer::sum);
        }
        return result;
    }

    private String eventKey(RecItem item) {
        if (item.getEventKey() != null && !item.getEventKey().trim().isEmpty()) {
            return "场次:" + item.getEventKey();
        }
        return item.getShopId() + ":" + item.getTitle().replaceAll("\\s+", "").toLowerCase(Locale.ROOT)
                + ":" + item.getStartsAt();
    }

    private String validate(RecFilter filter) {
        if (filter.getLimit() == null || filter.getLimit() < 1 || filter.getLimit() > 30) {
            return "推荐数量需在 1 到 30 之间";
        }
        if (filter.getFrom() != null && filter.getTo() != null && filter.getFrom().isAfter(filter.getTo())) {
            return "档期开始不得晚于结束";
        }
        if ((filter.getLng() == null) != (filter.getLat() == null)) {
            return "请同时提供经度和纬度";
        }
        if (filter.getLng() != null && (!inRange(filter.getLng(), -180, 180)
                || !inRange(filter.getLat(), -90, 90) || !inRange(filter.getRadiusKm(), 0.1, 500))) {
            return "经纬度或搜索半径无效";
        }
        return null;
    }

    private boolean inRange(Double value, double min, double max) {
        return value != null && value >= min && value <= max;
    }

    private String normalizeCity(String city) {
        if (city == null) {
            return null;
        }
        String name = city.trim().replaceFirst("市$", "");
        return name.isEmpty() || "全国".equals(name) ? null : name;
    }

    @Data
    private static class Profile {
        private Map<String, Double> categories = new HashMap<>();
        private Map<Long, Double> shops = new HashMap<>();
    }
}
