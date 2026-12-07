package com.zys.service.impl;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.json.JSONUtil;
import com.zys.dto.Result;
import com.zys.entity.ShopType;
import com.zys.mapper.ShopTypeMapper;
import com.zys.service.IShopTypeService;
import com.zys.utils.CacheClient;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.zys.utils.RedisConstants.SHOP_TYPE_CACHE_KEY;
import static com.zys.utils.RedisConstants.SHOP_TYPE_CACHE_TTL;

/**
 * @author 张又升
 * @since 2026-11-20
 */
@Service
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {

    // 仅在键不存在时回填，避免并发追加重复数据，并同时设置有效期。
    private static final DefaultRedisScript<Long> CACHE_SHOP_TYPES_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('exists', KEYS[1]) == 1 then return 0 end\n" +
            "for i = 2, #ARGV do redis.call('rpush', KEYS[1], ARGV[i]) end\n" +
            "return redis.call('expire', KEYS[1], ARGV[1])",
            Long.class);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private CacheClient cacheClient;

    @Override
    public Result queryTypeList() {
        List<ShopType> shopTypes = cacheClient.getLocal(SHOP_TYPE_CACHE_KEY, this::loadTypes);
        return CollectionUtil.isEmpty(shopTypes) ? Result.fail("商户类型不存在") : Result.ok(shopTypes);
    }

    private List<ShopType> loadTypes() {
        List<String> jsonList = stringRedisTemplate.opsForList().range(SHOP_TYPE_CACHE_KEY, 0, -1);
        if (CollectionUtil.isNotEmpty(jsonList)) {
            return jsonList.stream()
                    .map(json -> JSONUtil.toBean(json, ShopType.class))
                    .collect(Collectors.toList());
        }

        List<ShopType> shopTypes = query().orderByAsc("sort").list();
        if (CollectionUtil.isNotEmpty(shopTypes)) {
            List<String> args = new ArrayList<>(shopTypes.size() + 1);
            args.add(Long.toString(TimeUnit.MINUTES.toSeconds(SHOP_TYPE_CACHE_TTL)));
            shopTypes.forEach(shopType -> args.add(JSONUtil.toJsonStr(shopType)));
            stringRedisTemplate.execute(CACHE_SHOP_TYPES_SCRIPT, Collections.singletonList(SHOP_TYPE_CACHE_KEY),
                    args.toArray());
        }
        return shopTypes;
    }
}
