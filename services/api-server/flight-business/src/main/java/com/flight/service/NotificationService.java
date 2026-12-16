package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.entity.Notification;
import com.flight.entity.Order;
import com.flight.entity.User;
import com.flight.mapper.NotificationMapper;
import com.flight.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationMapper notificationMapper;
    private final OrderMapper orderMapper;

    /**
     * 航班状态变更时通知所有已购票用户。
     *
     * Wrapped in a single transaction so that a mid-loop crash does not
     * leave some users notified while others are silently skipped.
     */
    @Transactional
    public void notifyFlightStatusChange(Long flightId, String flightNo, String oldStatus, String newStatus) {
        String title;
        String type;
        if ("DELAYED".equals(newStatus)) {
            type = "FLIGHT_DELAY";
            title = "航班延误通知 - " + flightNo;
        } else if ("CANCELLED".equals(newStatus)) {
            type = "FLIGHT_CANCEL";
            title = "航班取消通知 - " + flightNo;
        } else {
            return; // NORMAL 等状态不推送
        }

        String content = String.format("您预订的航班 %s 状态已变更为：%s。请登录系统查看详情并及时处理。",
                flightNo, "DELAYED".equals(newStatus) ? "延误" : "取消");

        // 查找该航班的所有已付款订单用户
        List<Order> affectedOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getFlightId, flightId)
                        .in(Order::getStatus, "PAID", "PENDING"));

        for (Order order : affectedOrders) {
            Notification notif = new Notification();
            notif.setUserId(order.getUserId());
            notif.setType(type);
            notif.setTitle(title);
            notif.setContent(content);
            notif.setRelatedOrderId(order.getId());
            notif.setRelatedFlightId(flightId);
            notif.setIsRead(false);
            notif.setCreatedAt(LocalDateTime.now());
            notificationMapper.insert(notif);
        }
    }

    /**
     * 发送系统通知给指定用户
     */
    @Transactional
    public void sendSystemNotification(Long userId, String title, String content) {
        Notification notif = new Notification();
        notif.setUserId(userId);
        notif.setType("SYSTEM");
        notif.setTitle(title);
        notif.setContent(content);
        notif.setIsRead(false);
        notif.setCreatedAt(LocalDateTime.now());
        notificationMapper.insert(notif);
    }

    /**
     * Notify a user that their password was reset by an admin.
     *
     * <p>Creates an in-app {@link Notification} record of type
     * {@code PASSWORD_RESET}. In production this would also trigger an
     * async email and SMS containing the new temporary password; since no
     * email/SMS gateway is wired up in this environment, the external
     * delivery is logged as best-effort. All failures are caught and
     * logged so that notification problems never block the password reset
     * flow (the caller wraps this in a try-catch as a second line of
     * defense).</p>
     *
     * @param user          the target user (must have a non-null id)
     * @param tempPassword  the plaintext temporary password to communicate
     */
    public void sendPasswordResetNotification(User user, String tempPassword) {
        try {
            Notification notif = new Notification();
            notif.setUserId(user.getId());
            notif.setType("PASSWORD_RESET");
            notif.setTitle("密码重置通知");
            // Was: "新密码已发送至您的邮箱和手机" -- untrue. Nothing in this method sends
            // mail or SMS (there is no gateway wired up), so the message told users to expect a
            // delivery that never happened while their account was already locked out with an
            // unknown password.
            notif.setContent("您的账户密码已被管理员重置。请向管理员索取新的临时密码，登录后请立即修改。");
            notif.setIsRead(false);
            notif.setCreatedAt(LocalDateTime.now());
            notificationMapper.insert(notif);

            // Best-effort email/SMS — no gateway wired up, log for audit trail.
            // In production this would be dispatched asynchronously via an
            // EmailService / SmsService so the request thread is never blocked.
            log.info("Password reset notification dispatched: userId={}, email={}, phone={}",
                    user.getId(), user.getEmail(), user.getPhone());
        } catch (Exception e) {
            log.warn("Failed to send password reset notification to user {}: {}",
                    user.getId(), e.getMessage());
        }
    }

    /** Cap notifications returned to prevent unbounded memory use on long-lived accounts. */
    private static final int MAX_NOTIFICATIONS = 50;

    public List<Notification> getMyNotifications(Long userId) {
        return notificationMapper.selectList(
                new LambdaQueryWrapper<Notification>()
                        .eq(Notification::getUserId, userId)
                        .orderByDesc(Notification::getCreatedAt)
                        .last("LIMIT " + MAX_NOTIFICATIONS));
    }

    public long getUnreadCount(Long userId) {
        return notificationMapper.selectCount(
                new LambdaQueryWrapper<Notification>()
                        .eq(Notification::getUserId, userId)
                        .eq(Notification::getIsRead, false));
    }

    public void markAsRead(Long id, Long userId) {
        Notification notif = notificationMapper.selectById(id);
        if (notif != null && notif.getUserId().equals(userId)) {
            notif.setIsRead(true);
            notificationMapper.updateById(notif);
        }
    }

    public void markAllAsRead(Long userId) {
        // Single UPDATE statement instead of N individual updates
        LambdaUpdateWrapper<Notification> wrapper = new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getIsRead, false)
                .set(Notification::getIsRead, true);
        notificationMapper.update(null, wrapper);
    }
}