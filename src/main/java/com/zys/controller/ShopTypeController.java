package com.zys.controller;


import com.zys.dto.Result;
import com.zys.entity.ShopType;
import com.zys.limit.RateLimit;
import com.zys.service.IShopTypeService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.List;

/**
 * @author 张又升
 * @since 2026-11-20
 */
@RestController
@RequestMapping("/shop-type")
public class ShopTypeController {
    @Resource
    private IShopTypeService typeService;

    @RateLimit(global = 1000, ip = 60, user = 50)
    @GetMapping("list")
    public Result queryTypeList() {
//        List<ShopType> typeList = typeService
//                .query().orderByAsc("sort").list();
//        return Result.ok(typeList);
        return typeService.queryTypeList();
    }
}
