package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.WaitingQueue;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface WaitingQueueMapper extends BaseMapper<WaitingQueue> {

    /**
     * 查询已通知但确认窗口已过期的候补记录。
     * 用于候补超时清理任务扫描需要置为 EXPIRED 的记录。
     * 命中 idx_status_expire (status, expire_at) 索引。
     */
    @Select("SELECT * FROM waiting_queue WHERE status = 'NOTIFIED' AND expire_at < NOW()")
    List<WaitingQueue> selectExpiredNotified();

    /**
     * 持久化用户自定义通知确认窗口（分钟）。
     * 仅当记录仍处于 WAITING / NOTIFIED 状态时才更新，避免覆盖已终结记录。
     *
     * @param queueId        候补记录 ID
     * @param userId         归属用户 ID（权限校验）
     * @param timeoutMinutes 新超时分钟数（15 / 30 / 60）
     * @return 受影响行数（0 表示状态不允许或用户不匹配）
     */
    @Update("UPDATE waiting_queue SET notify_timeout_minutes = #{timeoutMinutes} "
            + "WHERE id = #{queueId} AND user_id = #{userId} AND status IN ('WAITING','NOTIFIED')")
    int updateNotifyTimeoutMinutes(@Param("queueId") Long queueId,
                                  @Param("userId") Long userId,
                                  @Param("timeoutMinutes") Integer timeoutMinutes);
}