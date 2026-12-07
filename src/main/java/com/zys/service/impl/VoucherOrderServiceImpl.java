package com.zys.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.zys.dto.Result;
import com.zys.entity.VoucherOrder;
import com.zys.mapper.VoucherOrderMapper;
import com.zys.service.ISeckillVoucherService;
import com.zys.service.IVoucherOrderService;
import com.zys.service.RecService;
import com.zys.utils.RedisIdWorker;
import com.zys.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    private static final int UNPAID = 1;
    private static final int PAID = 2;
    private static final int CLOSED = 4;
    private static final int CLOSE_BATCH_SIZE = 100;
    private static final String STREAM = "streams.order";
    private static final Consumer CONSUMER = Consumer.from("g1", "c1");
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT = script("seckill.lua");
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = script("release.lua");

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private RedissonClient redissonClient;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private RecService recService;
    @Value("${ticket.order.pay-timeout-minutes:15}")
    private long payTimeoutMinutes;

    private final ExecutorService orderExecutor = Executors.newSingleThreadExecutor();

    @PostConstruct
    private void startConsumer() {
        orderExecutor.submit(this::consumeOrders);
    }

    @PreDestroy
    private void stopConsumer() {
        orderExecutor.shutdownNow();
    }

    @Override
    public Result seckillVoucher(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(),
                voucherId.toString(), userId.toString(), Long.toString(orderId),
                LocalDateTime.now().withNano(0).toString());
        if (Long.valueOf(0).equals(result)) {
            return Result.ok(orderId);
        }
        return Result.fail(Long.valueOf(2).equals(result) ? "重复下单" : "库存不足");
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
        // 支付和关单都以未支付状态为更新条件，只有一次状态变更能成功。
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

    @Scheduled(fixedDelayString = "${ticket.order.close-interval-ms:30000}")
    public void closeExpiredOrders() {
        LocalDateTime cutoff = cutoff(LocalDateTime.now());
        List<VoucherOrder> expired;
        do {
            expired = query().eq("status", UNPAID).le("create_time", cutoff)
                    .orderByAsc("create_time", "id").last("LIMIT " + CLOSE_BATCH_SIZE).list();
            for (VoucherOrder order : expired) {
                closeOrder(order, cutoff);
            }
        } while (expired.size() == CLOSE_BATCH_SIZE);
        releaseClosedReservations();
    }

    private void closeOrder(VoucherOrder order, LocalDateTime cutoff) {
        transactionTemplate.executeWithoutResult(transaction -> {
            boolean closed = update().eq("id", order.getId()).eq("status", UNPAID)
                    .le("create_time", cutoff)
                    .set("status", CLOSED).set("stock_released", false)
                    .set("update_time", LocalDateTime.now()).update();
            if (closed && !seckillVoucherService.update().eq("voucher_id", order.getVoucherId())
                    .setSql("stock = stock + 1").update()) {
                update().eq("id", order.getId()).set("stock_released", true).update();
            }
        });
    }

    private void releaseClosedReservations() {
        List<VoucherOrder> orders;
        do {
            orders = query().eq("status", CLOSED).eq("stock_released", false)
                    .orderByAsc("id").last("LIMIT " + CLOSE_BATCH_SIZE).list();
            for (VoucherOrder order : orders) {
                releaseReservation(order);
                update().eq("id", order.getId()).eq("stock_released", false)
                        .set("stock_released", true).update();
            }
        } while (orders.size() == CLOSE_BATCH_SIZE);
    }

    private void releaseReservation(VoucherOrder order) {
        stringRedisTemplate.execute(RELEASE_SCRIPT, Collections.emptyList(),
                order.getVoucherId().toString(), order.getUserId().toString(), order.getId().toString());
    }

    private void consumeOrders() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                ensureConsumerGroup();
                while (!Thread.currentThread().isInterrupted()
                        && consumeOne(ReadOffset.from("0-0"), StreamReadOptions.empty().count(1))) {
                    // 优先处理上次未确认的订单。
                }
                while (!Thread.currentThread().isInterrupted()) {
                    consumeOne(ReadOffset.lastConsumed(), StreamReadOptions.empty()
                            .count(1).block(Duration.ofSeconds(2)));
                }
            } catch (RuntimeException exception) {
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
                log.warn("处理抢票订单失败，稍后重试：{}", exception.getMessage());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void ensureConsumerGroup() {
        try {
            stringRedisTemplate.opsForStream().createGroup(STREAM, ReadOffset.from("0-0"), CONSUMER.getGroup());
        } catch (DataAccessException exception) {
            String message = exception.getMostSpecificCause().getMessage();
            if (message == null || !message.contains("BUSYGROUP")) {
                throw exception;
            }
        }
    }

    private boolean consumeOne(ReadOffset offset, StreamReadOptions options) {
        List<MapRecord<String, Object, Object>> records = stringRedisTemplate.opsForStream().read(
                CONSUMER, options, StreamOffset.create(STREAM, offset));
        if (records == null || records.isEmpty()) {
            return false;
        }
        MapRecord<String, Object, Object> record = records.get(0);
        Map<Object, Object> fields = record.getValue();
        Object createdAt = fields.get("createTime");
        VoucherOrder order = new VoucherOrder()
                .setId(Long.valueOf(fields.get("id").toString()))
                .setVoucherId(Long.valueOf(fields.get("voucherId").toString()))
                .setUserId(Long.valueOf(fields.get("userId").toString()))
                .setCreateTime(createdAt == null ? LocalDateTime.now() : LocalDateTime.parse(createdAt.toString()));

        RLock lock = redissonClient.getLock("lock:order:" + order.getUserId() + ":" + order.getVoucherId());
        lock.lock();
        try {
            if (!createVoucherOrder(order)) {
                releaseReservation(order);
            }
            stringRedisTemplate.opsForStream().acknowledge(STREAM, CONSUMER.getGroup(), record.getId());
        } finally {
            lock.unlock();
        }
        return true;
    }

    private boolean createVoucherOrder(VoucherOrder order) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transaction -> {
            if (getById(order.getId()) != null) {
                return true;
            }
            boolean exists = query().eq("user_id", order.getUserId()).eq("voucher_id", order.getVoucherId())
                    .ne("status", CLOSED).count() > 0;
            if (exists || !seckillVoucherService.update().eq("voucher_id", order.getVoucherId())
                    .gt("stock", 0).setSql("stock = stock - 1").update()) {
                return false;
            }
            order.setStatus(UNPAID);
            if (!save(order)) {
                throw new IllegalStateException("无法创建订单");
            }
            return true;
        }));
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

    private static DefaultRedisScript<Long> script(String file) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(file));
        script.setResultType(Long.class);
        return script;
    }
}
