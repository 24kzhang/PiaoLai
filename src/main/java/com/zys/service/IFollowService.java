package com.zys.service;

import com.zys.dto.Result;
import com.zys.entity.Follow;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * @author 张又升
 * @since 2026-11-20
 */
public interface IFollowService extends IService<Follow> {

    Result follow(Long followUserId, Boolean isFollow);

    Result isFollow(Long followUserId);

    Result followCommons(Long id);
}
