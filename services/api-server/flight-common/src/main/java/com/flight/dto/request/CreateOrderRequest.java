package com.flight.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Getter
@Setter
public class CreateOrderRequest {
    @NotNull(message = "航班ID不能为空")
    private Long flightId;

    private Long seatId;
    @Size(min = 1, max = 50, message = "乘客姓名长度1-50字符")
    // 文案必须与正则一致：正则里没有 0-9，之前提示写「数字」会误导用户以为「张三3」可用。
    @Pattern(regexp = "^[\\u4e00-\\u9fa5a-zA-Z·\\- ]{1,50}$", message = "乘客姓名只能包含中文、字母、间隔号、空格和短横线")
    private String passengerName;
    private String passengerIdCard;
    private String passengerPhone;
    private String ticketType = "ADULT";

    /** Saved frequent-passenger ID, when the passenger is picked from the user's list. */
    private Long passengerId;

    /** For CHILD/INFANT: linked ADULT passenger ID. */
    private Long linkedAdultId;

    /** 订单联系人姓名 */
    private String contactName;
    /** 订单联系人手机号 */
    private String contactPhone;
    /** 订单联系人邮箱 */
    private String contactEmail;
    /** 优惠券码（可为空） */
    private String couponCode;
    /** 是否同意服务协议 */
    private Boolean agreeTerms;

    @Setter(AccessLevel.NONE)
    private List<@Valid PassengerInfo> passengers;

    public List<PassengerInfo> getPassengers() {
        return passengers != null ? Collections.unmodifiableList(passengers) : null;
    }

    public void setPassengers(List<PassengerInfo> passengers) {
        this.passengers = passengers != null ? new ArrayList<>(passengers) : null;
    }

    @AssertTrue(message = "请提供乘客信息：使用 passengers 列表或填写单乘客字段（passengerName/passengerIdCard/seatId）")
    public boolean isPassengerInfoValid() {
        if (passengers != null && !passengers.isEmpty()) {
            return true;
        }
        return passengerName != null && !passengerName.isBlank()
                && passengerIdCard != null && !passengerIdCard.isBlank()
                && seatId != null;
    }
}