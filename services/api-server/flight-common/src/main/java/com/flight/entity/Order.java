package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Order entity.
 *
 * SECURITY (PIPL/GDPR Compliance):
 * The following fields contain PII and MUST be encrypted at rest:
 *   - passengerName:   passenger's real name
 *   - passengerIdCard: national ID card number
 *   - passengerPhone:  phone number
 * See User.java for detailed encryption guidance.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("orders")
public class Order {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long flightId;
    private Long seatId;

    /** Deducted flight inventory segment id. Used to restore inventory on cancel/refund. */
    @TableField("segment_id")
    private Long segmentId;

    // PII: encrypt at rest
    private String passengerName;
    // PII: encrypt at rest (government ID)
    private String passengerIdCard;
    // PII: encrypt at rest
    private String passengerPhone;
    private String ticketType;

    /** 订单联系人姓名（非乘客 PII，不加密） */
    private String contactName;
    /** 订单联系人手机号（非乘客 PII，不加密） */
    private String contactPhone;
    /** 订单联系人邮箱（非乘客 PII，不加密） */
    private String contactEmail;
    /** 使用的优惠券 ID（可为空） */
    private Long couponId;
    /** 优惠券抵扣金额 */
    private BigDecimal couponAmount;

    /** 管理员备注 */
    private String adminRemark;

    /** For CHILD/INFANT orders: linked ADULT passenger ID. */
    @TableField("linked_adult_id")
    private Long linkedAdultId;

    /**
     * 本单实付金额（权威列，对应 paid_amount）。
     *
     * <p>普通订单 = 票面价 - 各类优惠；改签订单 = 本次改签的价差 + 改签费（降舱时为 0）。
     * 支付金额、退款金额、收入统计、里程累计、金额筛选一律以本列为准。</p>
     *
     * <p>历史上本语义与「票面价值」共用一列 {@code orders.price}，导致 D-15（退款基数为 0）、
     * D-16（退款超过渠道实收）、D-17（连续改签重复收费）三个资金缺陷。V71 拆出本列，
     * V72 删除了混用的 {@code price} 列，本列是唯一真相。</p>
     */
    @TableField("paid_amount")
    private BigDecimal paidAmount;

    /**
     * 票面价值（对应 ticket_value）：改签链上「当前这张票值多少钱」，即座位票价。
     *
     * <p>与 {@link #paidAmount} 的区别：改签时用户只付差价，但票面价值始终是整张新票的价格。
     * 退款手续费、改签差价、里程回滚、退款金额基数都必须基于票面价值计算，不能基于实付，
     * 否则连续改签会重复收费（D-17）。</p>
     */
    @TableField("ticket_value")
    private BigDecimal ticketValue;

    private BigDecimal discount; // discount amount in yuan

    /** Original price before discount. Maps to original_price column. */
    @TableField("original_price")
    private BigDecimal originalPrice;

    /** Ticket-type discount amount (CHILD 50%, INFANT 10%). 0 for ADULT. */
    @TableField("ticket_type_discount")
    private BigDecimal ticketTypeDiscount;

    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;
    private LocalDateTime refundedAt;
    private String groupOrderNo;  // 多乘客预订组号，同组订单共享

    /** Human-readable group ID, format: GRP-{timestamp}-{random4} */
    @TableField("group_id")
    private String groupId;

    /** Optimistic locking version. Incremented on each update. */
    @Version
    private Integer version = 0;

    /**
     * 本单实付金额（唯一权威解析入口）。
     *
     * <p>V72 起 {@code paid_amount} 是唯一真相：废弃列 {@code price} 已从实体与数据库删除，
     * 不再有任何回退路径。所有「用户实际付了多少钱」的场景（支付金额、退款上限、收入统计、
     * 里程累计、金额筛选、CSV 导出）都必须调用本方法。</p>
     *
     * <p>返回 {@link BigDecimal#ZERO} 而非 {@code null}，调用方无需再做空值判断。</p>
     */
    public BigDecimal resolvePaidAmount() {
        return paidAmount != null ? paidAmount : BigDecimal.ZERO;
    }

    /**
     * 票面价值：改签链上「当前这张票值多少钱」（座位票价，唯一权威解析入口）。
     *
     * <p>V72 起只读 {@code ticket_value}。退款手续费、改签差价、退款金额基数、里程回滚
     * 都必须调用本方法。</p>
     *
     * <p>注意：普通订单的票面价含未享受的优惠，退款必须按实付退，因此当订单带优惠
     * （{@code discount > 0}）时返回实付金额；改签订单没有优惠，此时票面价才是用户
     * 真正持有的价值。</p>
     *
     * <p>仅当 {@code ticket_value} 为空（数据库列为 NOT NULL，正常不会发生；只可能是单元测试
     * 手工构造的对象）时退化为实付金额，避免抛 NPE。</p>
     */
    public BigDecimal resolveTicketValue() {
        BigDecimal paid = resolvePaidAmount();
        if (ticketValue == null) {
            return paid;
        }
        boolean hasDiscount = discount != null && discount.compareTo(BigDecimal.ZERO) > 0;
        return hasDiscount ? paid : ticketValue;
    }
}
