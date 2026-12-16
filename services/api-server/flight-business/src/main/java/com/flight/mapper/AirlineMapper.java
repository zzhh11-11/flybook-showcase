package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Airline;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AirlineMapper extends BaseMapper<Airline> {
}
