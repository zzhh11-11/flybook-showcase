package com.flight.util;

import com.flight.exception.BadRequestException;

/**
 * 分页参数校验工具。
 * <p>
 * 统一校验 admin 分页端点的 page/size 参数，越界时抛出 {@link BadRequestException}
 * 以返回 HTTP 400 并附带合法范围提示。
 * </p>
 * <ul>
 *   <li>{@code page} 必须 {@code >= 1}（1-based）。</li>
 *   <li>{@code size} 必须 {@code 1 <= size <= 100}。</li>
 * </ul>
 */
public final class PageParamValidator {

    /** 允许的最大分页大小，防止过大查询拖慢 DB。 */
    public static final int MAX_PAGE_SIZE = 100;
    public static final int MIN_PAGE_NUMBER = 1;
    public static final int MIN_PAGE_SIZE = 1;

    private PageParamValidator() {
        // utility class
    }

    /**
     * 校验分页参数，越界抛出 {@link BadRequestException}。
     *
     * @param page 1-based 页码
     * @param size 每页大小
     */
    public static void validate(int page, int size) {
        if (page < MIN_PAGE_NUMBER) {
            throw new BadRequestException("分页参数 page 必须 >= " + MIN_PAGE_NUMBER);
        }
        if (size < MIN_PAGE_SIZE || size > MAX_PAGE_SIZE) {
            throw new BadRequestException("分页参数 size 必须 ∈ [" + MIN_PAGE_SIZE + ", " + MAX_PAGE_SIZE + "]");
        }
    }
}
