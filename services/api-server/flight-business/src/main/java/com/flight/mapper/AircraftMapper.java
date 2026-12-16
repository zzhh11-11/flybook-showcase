package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Aircraft;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AircraftMapper extends BaseMapper<Aircraft> {
}
