-- V62__clean_invalid_passenger_idcard.sql
-- 清理 passengers 表中不合规的 id_card 数据
-- 配合 IdCardValidator 的新校验规则：ADULT 接受 15/18 位身份证号，CHILD/INFANT 接受 6-20 位字母数字

-- Step 1: 扩展 id_card 字段长度从 VARCHAR(18) 到 VARCHAR(20)，支持 CHILD/INFANT 的出生证明号
ALTER TABLE passengers MODIFY COLUMN id_card VARCHAR(20) NOT NULL COMMENT '身份证号/证件号';

-- Step 2: 清理 ADULT 乘客中不符合 15 位或 18 位身份证格式的记录
-- 18位标准身份证号正则：^[1-9][0-9]{5}(19|20)[0-9]{2}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx]$
-- 15位老身份证号正则：^[1-9][0-9]{7}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}$
DELETE FROM passengers
WHERE ticket_type = 'ADULT'
AND id_card NOT REGEXP '^[1-9][0-9]{5}(19|20)[0-9]{2}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx]$'
AND id_card NOT REGEXP '^[1-9][0-9]{7}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}$';

-- Step 3: 清理 CHILD/INFANT 乘客中不符合 6-20 位字母数字格式的记录
DELETE FROM passengers
WHERE ticket_type IN ('CHILD', 'INFANT')
AND id_card NOT REGEXP '^[A-Za-z0-9]{6,20}$';

-- Step 4: 验证清理结果
SELECT
    (SELECT COUNT(*) FROM passengers) AS total_passengers,
    (SELECT COUNT(*) FROM passengers WHERE ticket_type = 'ADULT'
     AND id_card NOT REGEXP '^[1-9][0-9]{5}(19|20)[0-9]{2}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx]$'
     AND id_card NOT REGEXP '^[1-9][0-9]{7}(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])[0-9]{3}$'
    ) AS invalid_adult_count,
    (SELECT COUNT(*) FROM passengers WHERE ticket_type IN ('CHILD', 'INFANT')
     AND id_card NOT REGEXP '^[A-Za-z0-9]{6,20}$'
    ) AS invalid_child_infant_count;
