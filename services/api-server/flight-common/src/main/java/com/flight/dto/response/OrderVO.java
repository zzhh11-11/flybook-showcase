package com.flight.dto.response;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class OrderVO {
    private Long id;
    private String orderNo;
    private Long userId;
    private Long flightId;
    private Long seatId;
    private String flightNo;
    private String airlineName;
    private String departureCity;
    private String arrivalCity;
    private String departureAirportCode;  // IATA 三字码，如 PEK
    private String arrivalAirportCode;    // IATA 三字码，如 URC
    private LocalDateTime departureTime;
    private LocalDateTime arrivalTime;
    private String seatNo;
    private String cabinClassName;
    private String passengerName;
    private String passengerIdCard;
    private String passengerPhone;
    private String ticketType;
    private String contactName;
    private String contactPhone;
    private String contactEmail;
    private Long couponId;
    private BigDecimal couponAmount;
    private String adminRemark;
    private BigDecimal price;
    /** 用户订单列表专用。成功收款减成功退款，跨订单退票时单笔净额可以为负。 */
    private BigDecimal netPaidAmount;
    /** 尚在审核的申请金额，未从实付扣减。 */
    private BigDecimal pendingRefundAmount;
    private BigDecimal discount;
    private BigDecimal originalPrice;
    private BigDecimal ticketTypeDiscount;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;
    private LocalDateTime refundedAt;
    private String groupOrderNo;
    private String groupId;
    private Integer passengerCount;
}
