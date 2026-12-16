package com.flight.dto.request;

import com.flight.util.IdCardValidator;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class PassengerInfo {
    @NotBlank(message = "乘客姓名不能为空")
    private String name;

    @NotBlank(message = "身份证号不能为空")
    private String idCard;

    private String phone;

    private String ticketType = "ADULT";

    /** Each passenger may select a different seat */
    private Long seatId;

    /** For CHILD/INFANT: linked ADULT passenger ID (a saved frequent passenger). */
    private Long linkedAdultId;

    /** Saved frequent-passenger ID, when the passenger is picked from the user's list. */
    private Long passengerId;

    @AssertTrue(message = "身份证号格式不正确")
    private boolean isIdCardValid() {
        return IdCardValidator.validate(idCard, ticketType);
    }
}
