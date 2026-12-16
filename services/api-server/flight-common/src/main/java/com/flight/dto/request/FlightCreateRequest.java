package com.flight.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class FlightCreateRequest {

    @NotBlank(message = "航班号不能为空")
    @Pattern(regexp = "^[A-Z0-9]{2,6}$", message = "航班号格式无效")
    private String flightNo;

    @NotBlank(message = "航空公司代码不能为空")
    @Pattern(regexp = "^[A-Z0-9]{2,3}$", message = "航司代码格式不正确")
    private String airlineCode;

    @NotBlank(message = "航空公司名称不能为空")
    @Pattern(regexp = "^[\\u4e00-\\u9fa5a-zA-Z0-9_\\- ]{1,50}$", message = "航空公司名称只能包含中文、字母、数字、空格、下划线和短横线")
    private String airlineName;

    @NotBlank(message = "出发机场代码不能为空")
    @Pattern(regexp = "^[A-Z]{3}$", message = "机场代码格式不正确")
    private String departureAirportCode;

    private String departureAirportName;
    private String departureCity;

    @NotBlank(message = "到达机场代码不能为空")
    @Pattern(regexp = "^[A-Z]{3}$", message = "机场代码格式不正确")
    private String arrivalAirportCode;

    private String arrivalAirportName;
    private String arrivalCity;

    @NotNull(message = "出发时间不能为空")
    private LocalDateTime departureTime;

    @NotNull(message = "到达时间不能为空")
    private LocalDateTime arrivalTime;

    @NotNull(message = "飞行时长不能为空")
    @Min(value = 1, message = "飞行时长必须为正数")
    private Integer durationMinutes;

    @NotNull(message = "状态不能为空")
    private String status;

    private Boolean isDirect;

    @Min(value = 0, message = "准点率不能小于0")
    @Max(value = 100, message = "准点率不能大于100")
    private BigDecimal punctualityRate;

    @Min(value = 0, message = "行李额度不能为负")
    private Integer luggageAllowance;

    /**
     * Aircraft type code (e.g. 738 / 320 / 787).
     *
     * <p>V52__aircraft_fk_normalize.sql narrowed {@code flights.aircraft_type} to
     * {@code VARCHAR(10)} and added a foreign key to {@code aircrafts.code}, normalising the
     * historical values to three-character codes. The admin form still offered free text whose
     * placeholder read "B738 / A320" -- values that V52 had just made invalid -- so creating or
     * editing a flight failed with a raw 1406/1452 database error. Reject free text here, at the
     * API boundary, with a message that says what is expected.
     *
     * <p>Null is allowed: {@code @Pattern} skips null, and the column is nullable.</p>
     */
    @Pattern(regexp = "^[A-Za-z0-9]{0,10}$",
            message = "机型必须是机型代码（如 738、320、787），不能填写自由文本")
    private String aircraftType;

    @NotNull(message = "经济舱价格不能为空")
    @PositiveOrZero(message = "经济舱价格不能为负")
    private BigDecimal economyPrice;

    @Min(value = 0, message = "商务舱价格不能为负")
    private BigDecimal businessPrice;

    @Min(value = 0, message = "头等舱价格不能为负")
    private BigDecimal firstPrice;

    @NotNull(message = "经济舱座位数不能为空")
    @PositiveOrZero(message = "经济舱座位数不能为负")
    private Integer economySeats;

    @Min(value = 0, message = "商务舱座位数不能为负")
    private Integer businessSeats;

    @Min(value = 0, message = "头等舱座位数不能为负")
    private Integer firstSeats;
}
