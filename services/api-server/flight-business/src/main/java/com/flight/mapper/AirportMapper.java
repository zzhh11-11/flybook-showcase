package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Airport;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AirportMapper extends BaseMapper<Airport> {
}
