package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.FlightSeatSummary;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

/**
 * 航班座位预聚合表 Mapper。
 *
 * <p>主键为 (flight_id, cabin_class_id) 复合主键，MyBatis-Plus 的 selectById
 * 不适用，需用 selectList + LambdaQueryWrapper 按 flight_id 查询。</p>
 */
@Mapper
public interface FlightSeatSummaryMapper extends BaseMapper<FlightSeatSummary> {

    /**
     * 批量查询多个航班的座位预聚合数据（单次查询，避免 N+1）。
     */
    @Select({
        "<script>",
        "SELECT flight_id, cabin_class_id, total_seats, available_seats, locked_seats, sold_seats, min_price, version, updated_at",
        "FROM flight_seat_summary",
        "WHERE flight_id IN",
        "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
        "</script>"
    })
    List<FlightSeatSummary> selectByFlightIds(@Param("flightIds") Collection<Long> flightIds);

    /**
     * 查询单个航班的可用座位总数（微秒级单行查询）。
     */
    @Select("SELECT COALESCE(SUM(available_seats), 0) FROM flight_seat_summary WHERE flight_id = #{flightId}")
    int sumAvailableSeats(@Param("flightId") Long flightId);

    /**
     * 乐观锁扣减预聚合表余票：available_seats - 1，sold_seats + 1。
     * 仅在 available_seats > 0 时扣减，防止超卖。
     */
    @Update("UPDATE flight_seat_summary SET available_seats = available_seats - 1, "
            + "sold_seats = sold_seats + 1, version = version + 1, updated_at = NOW() "
            + "WHERE flight_id = #{flightId} AND cabin_class_id = #{cabinClassId} "
            + "AND available_seats > 0 AND version = #{version}")
    int decrementAvailableSeats(@Param("flightId") Long flightId,
                                @Param("cabinClassId") Long cabinClassId,
                                @Param("version") Integer version);

    /**
     * 乐观锁回补预聚合表余票：available_seats + 1，sold_seats - 1。
     * 取消/退款时调用。
     */
    @Update("UPDATE flight_seat_summary SET available_seats = available_seats + 1, "
            + "sold_seats = sold_seats - 1, version = version + 1, updated_at = NOW() "
            + "WHERE flight_id = #{flightId} AND cabin_class_id = #{cabinClassId} "
            + "AND version = #{version}")
    int incrementAvailableSeats(@Param("flightId") Long flightId,
                                @Param("cabinClassId") Long cabinClassId,
                                @Param("version") Integer version);

    /**
     * 更新某航班某舱位的最低票价（管理员修改舱位价格时调用）。
     *
     * @param flightId     航班 ID
     * @param cabinClassId 舱位 ID
     * @param newMinPrice  新最低票价
     * @return 受影响行数
     */
    @Update("UPDATE flight_seat_summary SET min_price = #{newMinPrice}, "
            + "version = version + 1, updated_at = NOW() "
            + "WHERE flight_id = #{flightId} AND cabin_class_id = #{cabinClassId}")
    int updateMinPrice(@Param("flightId") Long flightId,
                       @Param("cabinClassId") Long cabinClassId,
                       @Param("newMinPrice") BigDecimal newMinPrice);

    /**
     * 从 seats 表实时聚合重算指定航班的座位预聚合数据。
     * 使用 INSERT ... ON DUPLICATE KEY UPDATE 实现 upsert，确保 summary 与 seats 表一致。
     *
     * @param flightId 航班 ID
     * @return 受影响行数
     */
    @Update("INSERT INTO flight_seat_summary (flight_id, cabin_class_id, total_seats, available_seats, "
            + "locked_seats, sold_seats, min_price, version, updated_at) "
            + "SELECT s.flight_id, s.cabin_class_id, "
            + "COUNT(*) AS total_seats, "
            + "SUM(CASE WHEN s.status = 1 THEN 1 ELSE 0 END) AS available_seats, "
            + "SUM(CASE WHEN s.status = 2 THEN 1 ELSE 0 END) AS locked_seats, "
            + "SUM(CASE WHEN s.status = 3 THEN 1 ELSE 0 END) AS sold_seats, "
            + "MIN(s.price) AS min_price, 0, NOW() "
            + "FROM seats s WHERE s.flight_id = #{flightId} "
            + "GROUP BY s.cabin_class_id "
            + "ON DUPLICATE KEY UPDATE "
            + "total_seats = VALUES(total_seats), "
            + "available_seats = VALUES(available_seats), "
            + "locked_seats = VALUES(locked_seats), "
            + "sold_seats = VALUES(sold_seats), "
            + "min_price = VALUES(min_price), "
            + "version = version + 1, "
            + "updated_at = NOW()")
    int recomputeByFlightId(@Param("flightId") Long flightId);
}
