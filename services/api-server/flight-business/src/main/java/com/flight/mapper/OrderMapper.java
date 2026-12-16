package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 统计指定航班的活跃订单数。
     * <p>
     * 活跃订单定义：status ∈ PENDING/PAID/CONFIRMED/TICKETED，
     * 即未取消/退款/已结束的订单，删除航班前需校验以避免数据孤立。
     * </p>
     *
     * @param flightId 航班 ID
     * @return 活跃订单数
     */
    @Select("<script>"
            + "SELECT COUNT(*) FROM orders "
            + "WHERE flight_id = #{flightId} "
            + "AND status IN "
            + "<foreach collection='activeStatuses' item='s' open='(' separator=',' close=')'>"
            + "#{s}"
            + "</foreach>"
            + "</script>")
    long countActiveOrdersByFlightId(@Param("flightId") Long flightId,
                                     @Param("activeStatuses") List<String> activeStatuses);
}
