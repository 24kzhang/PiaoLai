-- 在启用订单到期关单之前，对现有数据库执行一次。
ALTER TABLE tb_voucher_order
    ADD COLUMN stock_released TINYINT(1) NOT NULL DEFAULT 1 COMMENT '关单后是否已回补缓存库存',
    ADD INDEX idx_order_expiry (status, create_time, id),
    ADD INDEX idx_order_stock_release (status, stock_released, id),
    ADD INDEX idx_order_user_voucher (user_id, voucher_id, status);
