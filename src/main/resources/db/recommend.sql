-- 可选的实际演出场次资料。未录入的旧票券可参加常规推荐，按档期筛选时只返回有场次资料的票券。
CREATE TABLE IF NOT EXISTS tb_ticket_event (
    voucher_id BIGINT UNSIGNED NOT NULL COMMENT '票档编号',
    event_key VARCHAR(80) DEFAULT NULL COMMENT '同一场次各票档共用的场次标识',
    category VARCHAR(20) NOT NULL COMMENT 'concert、comedy、theater、film、exhibit、festival',
    city VARCHAR(40) NOT NULL COMMENT '城市名称，例如杭州',
    starts_at DATETIME NOT NULL COMMENT '实际演出开始时间',
    ends_at DATETIME DEFAULT NULL COMMENT '实际演出结束时间',
    PRIMARY KEY (voucher_id),
    KEY idx_rec_event_start (starts_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_rec_signal (
    user_id BIGINT UNSIGNED NOT NULL COMMENT '用户编号',
    action VARCHAR(12) NOT NULL COMMENT '票务浏览、收藏或笔记点赞',
    target_id BIGINT UNSIGNED NOT NULL COMMENT '票档或笔记编号',
    happened_at DATETIME NOT NULL COMMENT '最近互动时间',
    PRIMARY KEY (user_id, action, target_id),
    KEY idx_rec_signal_user_time (user_id, happened_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 在已有项目库执行一次以下索引变更。
ALTER TABLE tb_voucher_order
    ADD INDEX idx_rec_order_user_time (user_id, pay_time),
    ADD INDEX idx_rec_order_paid_time (pay_time, status, voucher_id);
ALTER TABLE tb_seckill_voucher ADD INDEX idx_rec_sale_end (end_time);
ALTER TABLE tb_blog ADD INDEX idx_rec_blog_user_time (user_id, create_time);
ALTER TABLE tb_blog_comments ADD INDEX idx_rec_comment_user_time (user_id, create_time);
