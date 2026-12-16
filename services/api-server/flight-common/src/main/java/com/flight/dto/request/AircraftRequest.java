package com.flight.dto.request;

import lombok.Builder;
import lombok.Data;

/**
 * 机型新增 / 编辑请求体。
 *
 * <p>把机型的一组可选属性收敛为单个对象，避免服务层方法出现超长参数列表。</p>
 */
@Data
@Builder
public class AircraftRequest {

    /** 机型代码（IATA，如 320 / 738）。 */
    private String code;

    /** 制造商。 */
    private String manufacturer;

    /** 机型名称。 */
    private String model;

    /** 机身类别。 */
    private String category;

    /** 经济舱座位数。 */
    private Integer economySeats;

    /** 商务舱座位数。 */
    private Integer businessSeats;

    /** 头等舱座位数。 */
    private Integer firstSeats;

    /** 最大航程（km）。 */
    private Integer maxRangeKm;

    /** 巡航速度（km/h）。 */
    private Integer cruiseSpeedKmh;
}
