package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderTimelineVO {
    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        /** 事件类型：CREATED/PAID/REFUND_REQUESTED/REFUND_APPROVED/REFUND_REJECTED/CHANGE_REQUESTED/CHANGE_APPROVED/CHANGE_REJECTED/CANCELLED/REFUNDED */
        private String eventType;
        /** ISO 格式字符串 */
        private String eventTime;
        /** 中文描述 */
        private String eventDesc;
        /** 操作人 username，可为 null */
        private String operator;
    }
}
