package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Seat;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;

@Mapper
public interface SeatMapper extends BaseMapper<Seat> {

    @Update("UPDATE seats SET status=#{status}, version=version+1 WHERE id=#{seatId} AND version=#{version} AND status=#{expectedStatus}")
    int updateSeatWithLock(@Param("seatId") Long seatId,
                           @Param("status") Integer status,
                           @Param("version") Integer version,
                           @Param("expectedStatus") Integer expectedStatus);

    /**
     * 批量更新座位状态（按座位 ID 列表过滤）。
     * <p>
     * 用于 randomizeSeats 等批量场景，避免逐条 updateById 产生 N+1 SQL。
     * 单条 UPDATE 语句执行，version+1 维持乐观锁语义。
     * </p>
     *
     * @param ids    座位 ID 列表（非空）
     * @param status 目标状态枚举值（1=AVAILABLE, 2=LOCKED, 3=SOLD）
     * @return 受影响行数
     */
    @Update("<script>"
            + "UPDATE seats SET status=#{status}, version=version+1 "
            + "WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>"
            + "#{id}"
            + "</foreach>"
            + "</script>")
    int batchUpdateStatusByIds(@Param("ids") List<Long> ids, @Param("status") int status);

    /**
     * 批量更新某航班某舱位下可用座位的票价（管理员修改舱位价格时调用）。
     * 仅更新 AVAILABLE 状态的座位，不影响已售（SOLD）或锁定（LOCKED）的座位。
     *
     * @param flightId    航班 ID
     * @param cabinClassId 舱位 ID
     * @param newPrice    新票价
     * @return 受影响行数
     */
    @Update("UPDATE seats SET price=#{newPrice}, version=version+1 "
            + "WHERE flight_id=#{flightId} AND cabin_class_id=#{cabinClassId} "
            + "AND status=1")
    int updatePriceByCabin(@Param("flightId") Long flightId,
                           @Param("cabinClassId") Long cabinClassId,
                           @Param("newPrice") BigDecimal newPrice);
}
