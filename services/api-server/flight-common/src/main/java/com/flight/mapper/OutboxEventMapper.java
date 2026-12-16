package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.OutboxEvent;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Mapper for Transactional Outbox events.
 */
@Mapper
public interface OutboxEventMapper extends BaseMapper<OutboxEvent> {

    /**
     * Select pending events for processing.
     * Ordered by created_at to preserve FIFO processing.
     *
     * @param limit maximum number of events to process
     * @return list of pending outbox events
     */
    @Select("SELECT * FROM outbox_events "
            + "WHERE status = 'PENDING' "
            + "AND (retry_count IS NULL OR retry_count < 5) "
            + "ORDER BY created_at ASC "
            + "LIMIT #{limit}")
    List<OutboxEvent> selectPendingEvents(@Param("limit") int limit);

    /**
     * Mark event as published (sent to RabbitMQ, awaiting confirmation).
     *
     * @param id event ID
     * @param now current timestamp
     * @return rows affected
     */
    @Update("UPDATE outbox_events "
            + "SET status = 'PUBLISHED', updated_at = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markAsPublished(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * Mark event as completed (consumer confirmed receipt).
     *
     * @param id event ID
     * @param now current timestamp
     * @return rows affected
     */
    @Update("UPDATE outbox_events "
            + "SET status = 'COMPLETED', updated_at = #{now} "
            + "WHERE id = #{id} AND status = 'PUBLISHED'")
    int markAsCompleted(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * Mark event as failed after max retries.
     *
     * @param id event ID
     * @param error error message
     * @param now current timestamp
     * @return rows affected
     */
    @Update("UPDATE outbox_events "
            + "SET status = 'FAILED', last_error = #{error}, updated_at = #{now} "
            + "WHERE id = #{id}")
    int markAsFailed(@Param("id") Long id, @Param("error") String error, @Param("now") LocalDateTime now);

    /**
     * Increment retry count for an event.
     *
     * @param id event ID
     * @param error error message
     * @param now current timestamp
     * @return rows affected
     */
    @Update("UPDATE outbox_events "
            + "SET retry_count = IFNULL(retry_count, 0) + 1, "
            + "    last_error = #{error}, "
            + "    updated_at = #{now}, "
            + "    status = CASE WHEN IFNULL(retry_count, 0) + 1 >= 5 THEN 'FAILED' ELSE status END "
            + "WHERE id = #{id}")
    int incrementRetryCount(@Param("id") Long id, @Param("error") String error, @Param("now") LocalDateTime now);

    /**
     * Delete old completed events for cleanup (keep for 7 days).
     *
     * @param before delete events created before this timestamp
     * @return rows deleted
     */
    @Update("DELETE FROM outbox_events WHERE status = 'COMPLETED' AND created_at < #{before}")
    int deleteOldCompletedEvents(@Param("before") LocalDateTime before);
}
