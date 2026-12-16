package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminUserStatsVO {
    /** 用户总数 */
    private long total;
    /** 管理员数 */
    private long adminCount;
    /** 禁用账号数 */
    private long disabledCount;
    /** 今日新增 */
    private long todayNew;
    /** 近 7 日新增 */
    private long weeklyNew;
    /** 近 30 日新增 */
    private long monthlyNew;
    /** 近 7 日活跃用户数（以有订单 created_at 近 7 日为代理） */
    private long activeUsers7d;
    /** 近 30 日活跃用户数 */
    private long activeUsers30d;
    /** 付费用户数（有 PAID 状态订单的去重用户数） */
    private long payingUsers;
    /** 付费会员数（member_level 非空且非 "REGULAR"） */
    private long vipUsers;
}
