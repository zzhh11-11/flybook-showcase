package com.flight.gateway.log;

import com.fasterxml.jackson.core.JsonStreamContext;
import net.logstash.logback.mask.ValueMasker;

import java.util.regex.Pattern;

/**
 * 按正则对日志字段值做局部替换的脱敏器。
 *
 * <p>与 api-server 的 {@code com.flight.config.log.RegexFieldValueMasker} 实现一致：
 * 那套写法（{@code <valueMasker class="...">} + {@code <pattern>}/{@code <replacement>}）
 * 在本项目的 logstash-logback-encoder 7.4 上已验证可正常启动，故网关直接复用同一形态。
 *
 * <p>之所以不用按字段名的写法：该版本中 Joran 无法为没有 class 属性的嵌套元素
 * （如 {@code <fieldMasker>}）推断实现类，配置会导致启动失败。
 */
public class RegexFieldValueMasker implements ValueMasker {

    private Pattern pattern;
    private String replacement;

    public RegexFieldValueMasker() {
    }

    public void setPattern(String pattern) {
        this.pattern = Pattern.compile(pattern);
    }

    public void setReplacement(String replacement) {
        this.replacement = replacement;
    }

    @Override
    public Object mask(JsonStreamContext context, Object value) {
        if (value == null || pattern == null || replacement == null) {
            return value;
        }
        if (value instanceof String) {
            return pattern.matcher((String) value).replaceAll(replacement);
        }
        return value;
    }
}