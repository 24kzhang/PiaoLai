package com.zys.service;

import com.zys.dto.Result;
import com.zys.entity.Blog;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * @author 张又升
 * @since 2026-11-20
 */
public interface IBlogService extends IService<Blog> {

    Result queryHotBlog(Integer current);

    Result queryBlogById(Long id);

    Result likeBlog(Long id);

    Result queryBlogLikes(Long id);

    Result saveBlog(Blog blog);

    Result queryBlogOfFollow(Long max, Integer offset);

}
