package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.ExchangeRequest;
import com.flight.entity.ExchangeItem;
import com.flight.entity.ExchangeOrder;
import com.flight.entity.MileageRecord;
import com.flight.entity.Order;
import com.flight.entity.User;
import com.flight.exception.BadRequestException;
import com.flight.mapper.ExchangeItemMapper;
import com.flight.mapper.ExchangeOrderMapper;
import com.flight.mapper.MileageRecordMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MemberService {

    private final UserMapper userMapper;
    private final PiiCryptoService piiCryptoService;
    private final MileageRecordMapper mileageRecordMapper;
    private final ExchangeItemMapper exchangeItemMapper;
    private final ExchangeOrderMapper exchangeOrderMapper;
    private final OrderMapper orderMapper;

    // 等级阈值
    /** 兑换幂等键时间窗口（毫秒）。 */
    private static final long IDEMPOTENT_WINDOW_MS = 5000L;
    /** 年末时间点：月。 */
    private static final int YEAR_END_MONTH = 12;
    /** 年末时间点：日。 */
    private static final int YEAR_END_DAY = 31;
    /** 一日内最后小时。 */
    private static final int END_OF_DAY_HOUR = 23;
    /** 一日内最后分钟。 */
    private static final int END_OF_DAY_MINUTE = 59;
    /** 一日内最后秒。 */
    private static final int END_OF_DAY_SECOND = 59;
    /** 白银会员折扣率。 */
    private static final double SILVER_DISCOUNT_RATE = 0.03;
    /** 黄金会员折扣率。 */
    private static final double GOLD_DISCOUNT_RATE = 0.08;
    /** 白金会员折扣率。 */
    private static final double PLATINUM_DISCOUNT_RATE = 0.12;
    /** 黄金会员额外行李额（kg）。 */
    private static final int GOLD_EXTRA_BAGGAGE_KG = 10;
    /** 白金会员额外行李额（kg）。 */
    private static final int PLATINUM_EXTRA_BAGGAGE_KG = 30;
    private static final int SILVER_THRESHOLD = 1000;
    private static final int GOLD_THRESHOLD = 5000;
    private static final int PLATINUM_THRESHOLD = 20000;

    // 等级折扣率
    public static final Map<String, Double> DISCOUNT_RATES = Map.of(
            "BRONZE", 0.0,
            "SILVER", SILVER_DISCOUNT_RATE,
            "GOLD", GOLD_DISCOUNT_RATE,
            "PLATINUM", PLATINUM_DISCOUNT_RATE
    );

    // 等级免费退改签
    public static final Map<String, Boolean> FREE_CHANGE = Map.of(
            "BRONZE", false,
            "SILVER", false,
            "GOLD", false,
            "PLATINUM", true
    );

    // 等级免费退票
    public static final Map<String, Boolean> FREE_REFUND = Map.of(
            "BRONZE", false,
            "SILVER", false,
            "GOLD", false,
            "PLATINUM", true
    );

    /**
     * 获取会员等级配置列表（供前端会员中心展示等级权益）。
     *
     * <p>返回 4 个等级（BRONZE/SILVER/GOLD/PLATINUM），每个等级包含：
     * 等级代码、中文名、里程阈值、折扣率、免费退改签、贵宾休息室、
     * 优先登机、额外行李额度、下一等级代码。</p>
     */
    public List<Map<String, Object>> getLevelConfigList() {
        List<Map<String, Object>> list = new ArrayList<>();

        list.add(buildLevelConfig("BRONZE", "青铜", 0, 0.0, 0, "SILVER"));
        list.add(buildLevelConfig("SILVER", "白银", SILVER_THRESHOLD, SILVER_DISCOUNT_RATE, 0, "GOLD"));
        list.add(buildLevelConfig("GOLD", "黄金", GOLD_THRESHOLD, GOLD_DISCOUNT_RATE,
                GOLD_EXTRA_BAGGAGE_KG, "PLATINUM"));
        list.add(buildLevelConfig("PLATINUM", "白金", PLATINUM_THRESHOLD, PLATINUM_DISCOUNT_RATE,
                PLATINUM_EXTRA_BAGGAGE_KG, null));

        return list;
    }

    /**
     * 组装单个会员等级的展示配置。
     *
     * <p>免费退改签直接取自 {@link #FREE_CHANGE} / {@link #FREE_REFUND}，
     * 贵宾休息室与优先登机对 GOLD 及以上等级统一开放，避免权益在多处硬编码后失配。</p>
     */
    private Map<String, Object> buildLevelConfig(String level, String name, int threshold,
                                                 double discountRate, int extraBaggage,
                                                 String nextLevel) {
        boolean premium = "GOLD".equals(level) || "PLATINUM".equals(level);
        Map<String, Object> config = new HashMap<>();
        config.put("level", level);
        config.put("name", name);
        config.put("threshold", threshold);
        config.put("discountRate", discountRate);
        config.put("freeChange", FREE_CHANGE.getOrDefault(level, false));
        config.put("freeRefund", FREE_REFUND.getOrDefault(level, false));
        config.put("loungeAccess", premium);
        config.put("priorityBoarding", premium);
        config.put("extraBaggage", extraBaggage);
        config.put("nextLevel", nextLevel);
        return config;
    }

    /**
     * 支付成功后添加里程并检查等级升级，同时写入里程明细记录。
     *
     * @param userId  用户 ID
     * @param amount  支付金额（¥1 = 1 里程）
     * @param orderNo 关联订单号（用于里程明细追溯）
     */
    public void addMiles(Long userId, BigDecimal amount, String orderNo) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            return;
        }

        int earned = amount.setScale(0, RoundingMode.UP).intValue(); // ¥1 = 1里程
        int totalMiles = (user.getMiles() != null ? user.getMiles() : 0) + earned;
        String newLevel = calculateLevel(totalMiles);

        user.setMiles(totalMiles);
        user.setMemberLevel(newLevel);
        userMapper.updateById(user);

        // 写入里程明细
        MileageRecord record = new MileageRecord();
        record.setUserId(userId);
        record.setType("EARN");
        record.setMiles(earned);
        record.setBalanceAfter(totalMiles);
        record.setOrderNo(orderNo);
        record.setDescription("订单支付累计里程");
        record.setCreatedAt(LocalDateTime.now());
        mileageRecordMapper.insert(record);
    }

    /**
     * 退款后扣减里程并重新计算等级（与 addMiles 对称），同时写入里程明细记录。
     * <p>
     * 修复 BUG-001：原退款流程仅调用 seatService.releaseSeat 和状态机迁移，
     * 未回滚 payOrder 时增加的里程，导致会员里程虚高、等级不可逆。
     * 此方法按订单原始支付金额等量扣减，并使用 max(0, ...) 防止负数。
     * 等级随里程重新计算，若里程降至阈值以下会自动降级。
     * </p>
     *
     * @param userId  用户 ID
     * @param amount  订单原始支付金额
     * @param orderNo 关联订单号（用于里程明细追溯）
     */
    public void deductMiles(Long userId, BigDecimal amount, String orderNo) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            return;
        }

        int deducted = amount.setScale(0, RoundingMode.UP).intValue();
        int currentMiles = user.getMiles() != null ? user.getMiles() : 0;
        int totalMiles = Math.max(0, currentMiles - deducted);
        String newLevel = calculateLevel(totalMiles);

        user.setMiles(totalMiles);
        user.setMemberLevel(newLevel);
        userMapper.updateById(user);

        // 写入里程明细
        MileageRecord record = new MileageRecord();
        record.setUserId(userId);
        record.setType("REDEEM");
        record.setMiles(deducted);
        record.setBalanceAfter(totalMiles);
        record.setOrderNo(orderNo);
        record.setDescription("订单退款扣减里程");
        record.setCreatedAt(LocalDateTime.now());
        mileageRecordMapper.insert(record);
    }

    /**
     * 根据总里程计算会员等级
     */
    public static String calculateLevel(int miles) {
        if (miles >= PLATINUM_THRESHOLD) {
            return "PLATINUM";
        }
        if (miles >= GOLD_THRESHOLD) {
            return "GOLD";
        }
        if (miles >= SILVER_THRESHOLD) {
            return "SILVER";
        }
        return "BRONZE";
    }

    /**
     * 获取会员折扣率
     */
    public static double getDiscountRate(String level) {
        return DISCOUNT_RATES.getOrDefault(level != null ? level : "BRONZE", 0.0);
    }

    /**
     * 获取会员信息
     */
    public User getMemberInfo(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            return null;
        }
        user.setPassword(null);
        decryptPii(user);
        return user;
    }

    private void decryptPii(User user) {
        if (user == null) {
            return;
        }
        user.setRealName(piiCryptoService.decrypt(user.getRealName()));
        user.setIdCard(piiCryptoService.decrypt(user.getIdCard()));
        user.setPhone(piiCryptoService.decrypt(user.getPhone()));
        user.setEmail(piiCryptoService.decrypt(user.getEmail()));
    }

    /**
     * 获取下一级所需里程
     */
    public static int getMilesToNextLevel(String currentLevel, int currentMiles) {
        return switch (currentLevel != null ? currentLevel : "BRONZE") {
            case "BRONZE" -> SILVER_THRESHOLD - currentMiles;
            case "SILVER" -> GOLD_THRESHOLD - currentMiles;
            case "GOLD" -> PLATINUM_THRESHOLD - currentMiles;
            default -> 0; // PLATINUM 已满级
        };
    }

    /**
     * 获取下一级别名
     */
    public static String getNextLevelName(String currentLevel) {
        return switch (currentLevel != null ? currentLevel : "BRONZE") {
            case "BRONZE" -> "SILVER";
            case "SILVER" -> "GOLD";
            case "GOLD" -> "PLATINUM";
            default -> null;
        };
    }

    /**
     * 获取指定等级的里程阈值
     */
    public static int getLevelThreshold(String level) {
        return switch (level != null ? level : "BRONZE") {
            case "BRONZE" -> 0;
            case "SILVER" -> SILVER_THRESHOLD;
            case "GOLD" -> GOLD_THRESHOLD;
            case "PLATINUM" -> PLATINUM_THRESHOLD;
            default -> 0;
        };
    }

    // ------------------------------------------------------------------
    // 里程明细查询（Task 5）
    // ------------------------------------------------------------------

    /**
     * 分页查询当前用户的里程明细记录，支持按变动类型筛选。
     *
     * @param userId 用户 ID
     * @param type   变动类型（EARN/REDEEM/EXPIRE），为空则不筛选
     * @param page   页码（1-based）
     * @param size   每页条数
     * @return 分页结果
     */
    public IPage<MileageRecord> getMileageRecords(Long userId, String type, int page, int size) {
        Page<MileageRecord> p = new Page<>(page, size);
        LambdaQueryWrapper<MileageRecord> wrapper = new LambdaQueryWrapper<MileageRecord>()
                .eq(MileageRecord::getUserId, userId)
                .eq(type != null && !type.isEmpty(), MileageRecord::getType, type)
                .orderByDesc(MileageRecord::getCreatedAt);
        return mileageRecordMapper.selectPage(p, wrapper);
    }

    // ------------------------------------------------------------------
    // 兑换商品查询（Task 7）
    // ------------------------------------------------------------------

    /**
     * 查询上架（active=1）且有库存（stock>0）的兑换商品，按所需里程升序排列。
     */
    public List<ExchangeItem> getExchangeItems() {
        return exchangeItemMapper.selectList(
                new LambdaQueryWrapper<ExchangeItem>()
                        .eq(ExchangeItem::getActive, 1)
                        .gt(ExchangeItem::getStock, 0)
                        .orderByAsc(ExchangeItem::getMilesRequired)
        );
    }

    // ------------------------------------------------------------------
    // 积分兑换（Task 8）
    // ------------------------------------------------------------------

    /**
     * 积分兑换：校验幂等键、扣库存、扣里程、建兑换订单、写里程明细。
     * <p>
     * 异常约定：
     * <ul>
     *   <li>{@link BadRequestException}：里程余额不足（GlobalExceptionHandler 映射为 400）。</li>
     *   <li>{@link IllegalStateException}：业务校验失败（商品不存在/已下架、库存不足、
     *       数量非法、用户不存在），Controller 捕获后返回 400。</li>
     *   <li>{@link ResponseStatusException}（CONFLICT）：重复提交，Controller 不捕获，
     *       由框架直接返回 409。</li>
     * </ul>
     * </p>
     *
     * @param userId 用户 ID
     * @param req    兑换请求
     * @return 兑换订单号
     */
    @Transactional(rollbackFor = Exception.class)
    public String exchange(Long userId, ExchangeRequest req) {
        // 1. 幂等键校验：5 秒时间窗口内相同 userId+itemId+quantity 视为重复提交
        String idempotentKey = userId + ":" + req.itemId() + ":" + req.quantity()
                + ":" + (System.currentTimeMillis() / IDEMPOTENT_WINDOW_MS);
        Long existCount = exchangeOrderMapper.selectCount(
                new LambdaQueryWrapper<ExchangeOrder>()
                        .eq(ExchangeOrder::getUserId, userId)
                        .eq(ExchangeOrder::getIdempotentKey, idempotentKey)
        );
        if (existCount != null && existCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请勿重复提交");
        }

        // 2. 查商品
        ExchangeItem item = exchangeItemMapper.selectById(req.itemId());
        if (item == null || item.getActive() == null || item.getActive() != 1) {
            throw new IllegalStateException("商品不存在或已下架");
        }

        int quantity = req.quantity() != null ? req.quantity() : 1;
        if (quantity <= 0) {
            throw new IllegalStateException("数量必须大于0");
        }

        // 3. 校验库存（乐观锁扣库存：stock >= quantity 才扣减）
        int updated = exchangeItemMapper.update(null,
                new LambdaUpdateWrapper<ExchangeItem>()
                        .setSql("stock = stock - " + quantity)
                        .eq(ExchangeItem::getId, req.itemId())
                        .ge(ExchangeItem::getStock, quantity)
        );
        if (updated == 0) {
            throw new IllegalStateException("库存不足");
        }

        // 4. 计算里程消耗
        int milesCost = item.getMilesRequired() * quantity;

        // 5. 扣用户里程（乐观锁）
        User user = userMapper.selectById(userId);
        if (user == null) {
            // 回滚库存
            throw new IllegalStateException("用户不存在");
        }
        int currentMiles = user.getMiles() != null ? user.getMiles() : 0;
        if (currentMiles < milesCost) {
            throw new BadRequestException("里程余额不足");
        }
        int newMiles = currentMiles - milesCost;
        int userUpdated = userMapper.update(null,
                new LambdaUpdateWrapper<User>()
                        .set(User::getMiles, newMiles)
                        .set(User::getMemberLevel, calculateLevel(newMiles))
                        .eq(User::getId, userId)
                        .ge(User::getMiles, milesCost)
        );
        if (userUpdated == 0) {
            throw new BadRequestException("里程余额不足");
        }

        // 6. 建兑换订单
        String orderNo = "EX" + System.currentTimeMillis() + java.util.concurrent.ThreadLocalRandom.current().nextInt(1000);
        ExchangeOrder order = new ExchangeOrder();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setItemId(req.itemId());
        order.setQuantity(quantity);
        order.setMilesCost(milesCost);
        order.setStatus("SUCCESS");
        order.setAddress(req.address());
        order.setIdempotentKey(idempotentKey);
        order.setCreatedAt(LocalDateTime.now());
        exchangeOrderMapper.insert(order);

        // 7. 写里程明细
        MileageRecord record = new MileageRecord();
        record.setUserId(userId);
        record.setType("REDEEM");
        record.setMiles(milesCost);
        record.setBalanceAfter(newMiles);
        record.setOrderNo(orderNo);
        record.setDescription("兑换商品:" + item.getName());
        record.setCreatedAt(LocalDateTime.now());
        mileageRecordMapper.insert(record);

        return orderNo;
    }

    // ------------------------------------------------------------------
    // 年度统计（Task 10）
    // ------------------------------------------------------------------

    /**
     * 统计当年累计获得的里程（仅 EARN 类型）。
     */
    public int getYearlyMiles(Long userId) {
        int year = LocalDate.now().getYear();
        LocalDateTime start = LocalDateTime.of(year, 1, 1, 0, 0);
        LocalDateTime end = LocalDateTime.of(year, YEAR_END_MONTH, YEAR_END_DAY, END_OF_DAY_HOUR, END_OF_DAY_MINUTE, END_OF_DAY_SECOND);
        List<MileageRecord> records = mileageRecordMapper.selectList(
                new LambdaQueryWrapper<MileageRecord>()
                        .eq(MileageRecord::getUserId, userId)
                        .eq(MileageRecord::getType, "EARN")
                        .between(MileageRecord::getCreatedAt, start, end)
        );
        return records.stream().mapToInt(MileageRecord::getMiles).sum();
    }

    /**
     * 统计当年有效飞行次数（订单状态为 PAID/TICKETED/COMPLETED）。
     */
    public int getYearlyFlights(Long userId) {
        int year = LocalDate.now().getYear();
        LocalDateTime start = LocalDateTime.of(year, 1, 1, 0, 0);
        LocalDateTime end = LocalDateTime.of(year, YEAR_END_MONTH, YEAR_END_DAY, END_OF_DAY_HOUR, END_OF_DAY_MINUTE, END_OF_DAY_SECOND);
        Long count = orderMapper.selectCount(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .in(Order::getStatus, "PAID", "TICKETED", "COMPLETED")
                        .between(Order::getCreatedAt, start, end)
        );
        return count != null ? count.intValue() : 0;
    }
}
