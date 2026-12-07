package com.zys.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.zys.dto.Result;
import com.zys.entity.SeckillVoucher;
import com.zys.entity.VoucherOrder;
import com.zys.mapper.VoucherOrderMapper;
import com.zys.service.ISeckillVoucherService;
import com.zys.service.IVoucherOrderService;
import com.zys.service.RecService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.zys.utils.RedisIdWorker;
import com.zys.utils.SimpleRedisLock;
import com.zys.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * @author 张又升
 * @since 2026-11-20
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    private static final int UNPAID = 1;
    private static final int PAID = 2;

    @Resource
    private RecService recService;
    @Value("${ticket.order.pay-timeout-minutes:15}")
    private long payTimeoutMinutes;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private RedissonClient redissonClient;

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    private ExecutorService seckill_oder_executor = Executors.newSingleThreadExecutor();

    @PostConstruct
    private void init() {
        seckill_oder_executor.submit(new VoucherOrderHandler());
    }

    private class VoucherOrderHandler implements Runnable {
        String queueName = "streams.order";
        @Override
        public void run() {
            while (true) {
                try {
                    // 1.获取队列中的订单信息 XREADGROUP GROUP g1 c1 COUNT 1 BLOCK 2000 STREAMS streams.order >
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1"),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                            StreamOffset.create(queueName, ReadOffset.lastConsumed())
                    );
                    // 2。判断消息获取是否成功
                    if (list == null || list.isEmpty()) {
                        // 如果获取失败，说明没有消息，继续下一次循环
                        continue;
                    }
                    // 3. 解析消息中的订单信息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> value = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(value, new VoucherOrder(), true);
                    // 4.如果获取成功，可以下单
                    handleVoucherOrder(voucherOrder);
                    // 5.ACK确认 SACK streams.order g1 c1
                    stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
                } catch (Exception e) {
                    log.error("处理订单失败: {}", e.getMessage());
                    try {
                        handlePendingList();
                    } catch (InterruptedException ex) {
                        throw new RuntimeException(ex);
                    }
                }
            }
        }
        }

        private void handlePendingList() throws InterruptedException {
        String queueName = "streams.order";
            while (true) {
                try {
                    // 1.获取pending-list中的订单信息 XREADGROUP GROUP g1 c1 COUNT 1 BLOCK 2000 STREAMS streams.order 0
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1"),
                            StreamReadOptions.empty().count(1),
                            StreamOffset.create(queueName, ReadOffset.from("0"))
                    );
                    // 2。判断消息获取是否成功
                    if (list == null || list.isEmpty()) {
                        // 如果获取失败，说明pending-list没有异常消息
                        break;
                    }
                    // 3. 解析消息中的订单信息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> value = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(value, new VoucherOrder(), true);
                    // 4.如果获取成功，可以下单
                    handleVoucherOrder(voucherOrder);
                    // 5.ACK确认 SACK streams.order g1 c1
                    stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
                } catch (Exception e) {
                    log.error("处理pending-list订单失败: {}", e.getMessage());
                    Thread.sleep(50);
                }
        }
    }
//    private BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024 * 1024);
//    private class VoucherOrderHandler implements Runnable {
//        @Override
//        public void run() {
//            while (true) {
//                try {
//                    // 获取队列中的订单信息
//                    VoucherOrder voucherOrder = orderTasks.take();
//                    // 创建订单
//                    handleVoucherOrder(voucherOrder);
//                } catch (Exception e) {
//                    log.error("处理订单失败: {}", e.getMessage());
//                }
//            }
//        }
//    }
    public void handleVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        // 创建锁对象
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        //获取锁
        boolean isLock = lock.tryLock();
        // 判断是否获取锁
        if (!isLock) {
            log.error("不允许重复下单");
            return;
        }
        try {
            // 拿到代理对象
            proxy.createVoucherOrder(voucherOrder);
        } finally {
            lock.unlock();
        }
    }


    @Override
    public Result queryOrder(Long orderId) {
        VoucherOrder order = findOwnOrder(orderId, UserHolder.getUser().getId());
        return order == null ? Result.fail("订单不存在或仍在创建") : Result.ok(orderDetails(order));
    }

    @Override
    public Result payOrder(Long orderId) {
        Long userId = UserHolder.getUser().getId();
        LocalDateTime now = LocalDateTime.now();
        // 只更新仍在支付期限内的未支付订单。
        boolean updated = update().eq("id", orderId).eq("user_id", userId).eq("status", UNPAID)
                .gt("create_time", cutoff(now))
                .set("status", PAID).set("pay_time", now).set("update_time", now).update();
        if (updated) {
            recService.invalidate(userId);
        }

        VoucherOrder order = findOwnOrder(orderId, userId);
        if (order == null) {
            return Result.fail("订单不存在或仍在创建");
        }
        if (!Integer.valueOf(PAID).equals(order.getStatus())) {
            return Result.fail("订单已超过支付期限或无法支付");
        }
        return Result.ok(orderDetails(order));
    }

    private VoucherOrder findOwnOrder(Long orderId, Long userId) {
        return query().eq("id", orderId).eq("user_id", userId).one();
    }

    private Map<String, Object> orderDetails(VoucherOrder order) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("id", order.getId().toString());
        details.put("voucherId", order.getVoucherId().toString());
        details.put("status", order.getStatus());
        details.put("createTime", order.getCreateTime());
        details.put("expireTime", order.getCreateTime().plusMinutes(payTimeoutMinutes));
        details.put("payTime", order.getPayTime());
        return details;
    }

    private LocalDateTime cutoff(LocalDateTime now) {
        return now.minusMinutes(payTimeoutMinutes);
    }

    private IVoucherOrderService proxy;
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 获取用户
        Long userId = UserHolder.getUser().getId();
        // 获取订单id
        Long orderId = redisIdWorker.nextId("order");
        //1.执行lua脚本
        Long result = stringRedisTemplate
                .execute(SECKILL_SCRIPT, Collections.emptyList(), voucherId.toString(), userId.toString(),String.valueOf(orderId));
        //2.判断结果是否为0
        int r = result.intValue();
        if (r != 0){
            //2.1 不为0，无购买资格
            return Result.fail(r == 1 ? "库存不足" : "重复下单");
        }
        // 3.获取代理对象
        proxy = (IVoucherOrderService) AopContext.currentProxy();
        //3.返回订单id
        return Result.ok(orderId);
    }
//    @Override
//    public Result seckillVoucher(Long voucherId) {
//        // 获取用户
//        Long userId = UserHolder.getUser().getId();
//        //1.执行lua脚本
//        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(), voucherId.toString(), userId.toString());
//        //2.判断结果是否为0
//        int r = result.intValue();
//        if (r != 0){
//            //2.1 不为0，无购买资格
//            return Result.fail(r == 1 ? "库存不足" : "重复下单");
//        }
//        //2.2 为0，有购买资格，把下单信息保存到阻塞队列中
//        VoucherOrder voucherOrder = new VoucherOrder();
//        Long orderId = redisIdWorker.nextId("order");
//        voucherOrder.setId(orderId);//订单id
//        voucherOrder.setUserId(userId);//用户id
//        voucherOrder.setVoucherId(voucherId);//优惠券id
//        //2.3 放入阻塞队列
//        orderTasks.add(voucherOrder);
//        // 3.获取代理对象
//        proxy = (IVoucherOrderService) AopContext.currentProxy();
//        //3.返回订单id
//        return Result.ok(orderId);
//    }




//    @Override
//    public Result seckillVoucher(Long voucherId) {
//
//        //1. 查询优惠券
//        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
//        //2. 判断秒杀是否开始
//        if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
//            return Result.fail("秒杀尚未开始");
//        }
//
//        //3.判断秒杀是否结束
//        if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
//            return Result.fail("秒杀已经结束");
//        }
//        //4.判断库存是否充足
//        if (voucher.getStock() <= 0) {
//            return Result.fail("库存不足");
//        }
//        //5. 一人一单
//        Long userId = UserHolder.getUser().getId();
////        synchronized(userId.toString().intern()) {// 去字符串常量池找存在的字符串
////            // 获取代理对象   事务
////            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
////            return proxy.createVoucherOrder(voucherId);
////        }
//        // 创建锁对象
////        SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
//        RLock lock = redissonClient.getLock("lock:order:" + userId);
//        //获取锁
//        boolean isLock = lock.tryLock();
//        // 判断是否获取锁
//        if (!isLock) {
//            return Result.fail("请稍后重试");
//        }
//        try {
//            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
//            return proxy.createVoucherOrder(voucherId);
//        } finally {
//            lock.unlock();
//        }
//
//    }

    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        //5. 一人一单
        Long userId = voucherOrder.getUserId();
        //5.1 查询订单
        int count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId()).count();
        //5.2 判断是否存在
        if (count > 0) {
            log.error("您已经秒杀过该优惠券");
            return;
        }
        //6.扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherOrder.getVoucherId()).gt("stock", 0)
                .update();
        if (!success) {
            log.error("库存不足");
            return;
        }
        //7.创建订单
        save(voucherOrder);
    }
}
