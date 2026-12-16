package com.flight.service;

import com.flight.entity.AuditLog;
import com.flight.mapper.AuditLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 审计记录写入器。
 *
 * <p>审计必须走<b>独立事务</b>（{@code REQUIRES_NEW}）：它记录的是「有人做过这个操作」这一事实，
 * 不应随业务事务一起回滚 —— 否则失败/被回滚的操作恰恰没有痕迹，而它们才是最需要留痕的那批。</p>
 *
 * <p>刻意做成独立 Bean，而不是用 {@code self} 自注入代理：自注入一旦缺失（单元测试、手工构造、
 * 后续重构），审计写入会被调用方的 try/catch 静默吞掉，且<b>没有任何测试会变红</b>。
 * 独立 Bean 让这个协作者可以在测试里被断言 —— 审计「写了没有」必须是可验证的。</p>
 */
@Component
@RequiredArgsConstructor
public class AuditLogWriter {

    private final AuditLogMapper auditLogMapper;

    /** 在独立事务中落库一条审计记录。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void write(AuditLog auditLog) {
        auditLogMapper.insert(auditLog);
    }
}
