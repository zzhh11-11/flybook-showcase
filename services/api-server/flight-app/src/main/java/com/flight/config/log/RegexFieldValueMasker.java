package com.flight.config.log;

import com.fasterxml.jackson.core.JsonStreamContext;
import net.logstash.logback.mask.ValueMasker;

import java.util.regex.Pattern;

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