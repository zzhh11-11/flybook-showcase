package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Route;
import org.apache.ibatis.annotations.Mapper;

/**
 * 航线管理 Mapper。列表筛选用 LambdaQueryWrapper（见 RouteService），
 * 无自定义 SQL。
 */
@Mapper
public interface RouteMapper extends BaseMapper<Route> {
}
