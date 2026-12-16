package com.flight.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 积分兑换请求。
 *
 * @param itemId  兑换商品 ID
 * @param quantity 兑换数量（可选，默认 1）
 * @param address 收货地址（可选）
 */
public record ExchangeRequest(
        @NotNull Long itemId,
        @NotNull @Min(1) Integer quantity,
        String address
) {
}
