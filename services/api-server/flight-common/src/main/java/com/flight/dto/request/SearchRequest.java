package com.flight.dto.request;

import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.util.Locale;

@Data
public class SearchRequest {

    @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "日期格式必须为yyyy-MM-dd")
    private String date;

    private String flightNo;

    // 机场码大小写不敏感：客户端传 pek/sha 也接受，统一归一化为大写后再查询
    // （ES/DB/缓存层均按大写处理，避免因大小写差异返回 400 或空结果）。
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "出发机场代码必须为3个字母")
    private String from;

    @Pattern(regexp = "^[A-Za-z]{3}$", message = "到达机场代码必须为3个字母")
    private String to;

    @Pattern(regexp = "^[A-Za-z]{3}$", message = "中转机场代码必须为3个字母")
    private String via;

    private Boolean autoTransit;

    /** Flexible date search: when true, expand search to ±dateRange days */
    private Boolean flexible;

    /** Number of days to expand on each side (default 3 when flexible is true) */
    private Integer dateRange;

    public void setFrom(String from) {
        this.from = normalizeCode(from);
    }

    public void setTo(String to) {
        this.to = normalizeCode(to);
    }

    public void setVia(String via) {
        this.via = normalizeCode(via);
    }

    private static String normalizeCode(String code) {
        return code == null ? null : code.trim().toUpperCase(Locale.ROOT);
    }
}
