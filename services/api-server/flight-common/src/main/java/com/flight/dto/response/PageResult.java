package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 通用分页结果封装。
 *
 * @param <T> 列表元素类型
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PageResult<T> {
    /** 当前页数据 */
    private List<T> content;
    /** 符合条件的总记录数（filter 后） */
    private long total;
    /** 当前页码（0-based） */
    private int page;
    /** 每页大小 */
    private int size;
    /** 总页数 */
    private int totalPages;

    public PageResult(List<T> content, long total, int page, int size) {
        this.content = content;
        this.total = total;
        this.page = page;
        this.size = size;
        this.totalPages = size > 0 ? (int) ((total + size - 1) / size) : 0;
    }
}
