package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
public class OrderDetailVO extends OrderVO {
    private String buyerUsername;
    private String buyerEmail;
    private String buyerPhone;
    private List<PaymentRecordVO> payments;
    private List<ChangeRefundVO> changeRefunds;
}
