-- V63: Add passenger profile fields (email/birthDate/gender/nationality/passportNo/passportExpiry)
-- Aligns backend Passenger entity with frontend CreatePassengerRequest fields.
-- These fields are optional (DEFAULT NULL) and do not affect existing rows.

ALTER TABLE passengers
    ADD COLUMN email VARCHAR(100) DEFAULT NULL COMMENT '邮箱',
    ADD COLUMN birth_date DATE DEFAULT NULL COMMENT '出生日期',
    ADD COLUMN gender VARCHAR(10) DEFAULT NULL COMMENT '性别 MALE/FEMALE/OTHER',
    ADD COLUMN nationality VARCHAR(50) DEFAULT NULL COMMENT '国籍',
    ADD COLUMN passport_no VARCHAR(30) DEFAULT NULL COMMENT '护照号',
    ADD COLUMN passport_expiry DATE DEFAULT NULL COMMENT '护照有效期';

-- Verify columns added
SELECT
    COLUMN_NAME,
    DATA_TYPE,
    IS_NULLABLE
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'passengers'
  AND COLUMN_NAME IN ('email', 'birth_date', 'gender', 'nationality', 'passport_no', 'passport_expiry');
