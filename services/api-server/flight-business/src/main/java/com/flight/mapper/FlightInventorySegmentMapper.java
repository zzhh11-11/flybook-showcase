package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.FlightInventorySegment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface FlightInventorySegmentMapper extends BaseMapper<FlightInventorySegment> {

    /**
     * 乐观锁扣减库存 — 仅在 available_seats > 0 时扣减
     */
    @Update("UPDATE flight_inventory_segments SET available_seats = available_seats - 1, version = version + 1 "
            + "WHERE id = #{id} AND available_seats > 0 AND version = #{version}")
    int decrementSeats(@Param("id") Long id, @Param("version") Integer version);

    /**
     * 乐观锁回补库存
     */
    @Update("UPDATE flight_inventory_segments SET available_seats = available_seats + 1, version = version + 1 "
            + "WHERE id = #{id} AND version = #{version}")
    int incrementSeats(@Param("id") Long id, @Param("version") Integer version);
}
