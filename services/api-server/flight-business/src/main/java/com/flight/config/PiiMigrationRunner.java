package com.flight.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.User;
import com.flight.mapper.UserMapper;
import com.flight.service.PiiCryptoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * One-time application startup migration that encrypts any existing plaintext
 * PII values in the users table.
 *
 * <p>Plaintext rows are identified by the absence of the {@code enc:} prefix
 * on any of the four PII columns. The runner updates each matching row in
 * place, idempotently re-encrypting only values that are not already prefixed.</p>
 *
 * <p>Disabled in tests via {@code pii.encryption.migration.enabled=false} to
 * avoid interfering with test data setup.</p>
 */
@Component
@ConditionalOnProperty(
        name = "pii.encryption.migration.enabled",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class PiiMigrationRunner implements ApplicationRunner {

    private static final String ENCRYPTED_PREFIX = "enc:";

    private final UserMapper userMapper;
    private final PiiCryptoService piiCryptoService;

    @Override
    public void run(ApplicationArguments args) {
        log.info("Scanning for plaintext user PII values to encrypt");

        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .and(w -> w.notLike(User::getRealName, ENCRYPTED_PREFIX + "%").or().isNull(User::getRealName))
                .or(w -> w.notLike(User::getIdCard, ENCRYPTED_PREFIX + "%").or().isNull(User::getIdCard))
                .or(w -> w.notLike(User::getPhone, ENCRYPTED_PREFIX + "%").or().isNull(User::getPhone))
                .or(w -> w.notLike(User::getEmail, ENCRYPTED_PREFIX + "%").or().isNull(User::getEmail));

        List<User> users = userMapper.selectList(wrapper);
        if (users.isEmpty()) {
            log.info("No plaintext user PII values found");
            return;
        }

        int count = 0;
        for (User user : users) {
            encryptIfNeeded(user);
            userMapper.updateById(user);
            count++;
        }
        log.info("Encrypted plaintext PII for {} users", count);
    }

    private void encryptIfNeeded(User user) {
        user.setRealName(piiCryptoService.encrypt(user.getRealName()));
        user.setIdCard(piiCryptoService.encrypt(user.getIdCard()));
        user.setPhone(piiCryptoService.encrypt(user.getPhone()));
        user.setEmail(piiCryptoService.encrypt(user.getEmail()));
    }
}