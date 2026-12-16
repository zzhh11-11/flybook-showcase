CREATE TABLE IF NOT EXISTS email_failures (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    recipient VARCHAR(255) NOT NULL,
    subject VARCHAR(500),
    content TEXT,
    provider VARCHAR(50),
    error_message VARCHAR(1000),
    retry_count INT DEFAULT 0,
    status VARCHAR(20) DEFAULT 'PENDING',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    last_retry_at DATETIME
);

CREATE INDEX idx_email_failures_status ON email_failures(status);
CREATE INDEX idx_email_failures_recipient ON email_failures(recipient);
CREATE INDEX idx_email_failures_created_at ON email_failures(created_at);
