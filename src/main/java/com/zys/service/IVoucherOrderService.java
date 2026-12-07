package com.zys.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.zys.dto.Result;
import com.zys.entity.VoucherOrder;

public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);

    Result queryOrder(Long orderId);

    Result payOrder(Long orderId);
}
