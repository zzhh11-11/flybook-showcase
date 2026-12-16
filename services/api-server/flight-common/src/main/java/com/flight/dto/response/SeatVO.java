package com.flight.dto.response;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class SeatVO {
    private Long id;
    private Long flightId;
    private Long cabinClassId;
    private String cabinClassName;
    private String seatNo;
    private Integer rowNo;
    private Integer colNo;
    private Boolean isWindow;
    private Boolean isAisle;
    private Boolean isEmergencyExit;
    private String status;
    private BigDecimal price;
    /** Buyer username for SOLD seats */
    private String buyerName;
    /** Order number for SOLD seats */
    private String orderNo;
}
