package com.zys.mapper;

import com.zys.dto.RecFilter;
import com.zys.dto.RecItem;
import com.zys.dto.RecSignal;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface RecMapper {
    List<RecSignal> purchases(@Param("userId") long userId, @Param("since") LocalDateTime since);

    List<RecSignal> ticketSignals(@Param("userId") long userId, @Param("since") LocalDateTime since);

    List<RecSignal> blogSignals(@Param("userId") long userId, @Param("since") LocalDateTime since);

    List<RecItem> candidates(@Param("f") RecFilter filter, @Param("route") String route,
                             @Param("categories") List<String> categories, @Param("shops") List<Long> shops,
                             @Param("take") int take);

    boolean ticketExists(@Param("voucherId") long voucherId);

    int saveTicketSignal(@Param("userId") long userId, @Param("targetId") long voucherId,
                         @Param("action") String action, @Param("now") LocalDateTime now);

    int saveBlogLike(@Param("userId") long userId, @Param("targetId") long blogId, @Param("now") LocalDateTime now);

    int removeBlogLike(@Param("userId") long userId, @Param("targetId") long blogId);
}
