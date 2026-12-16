package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Passenger;
import org.apache.ibatis.annotations.Mapper;

/**
 * MyBatis-Plus mapper for the passengers table.
 */
@Mapper
public interface PassengerMapper extends BaseMapper<Passenger> {
}
