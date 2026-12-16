-- V54: 支持儿童/婴儿乘客关联成人乘客（儿童/婴儿票自动关联成人）
-- 在 passengers 表增加 linked_adult_id 列，指向同一用户下的 ADULT 乘客。
ALTER TABLE passengers
    ADD COLUMN linked_adult_id BIGINT DEFAULT NULL COMMENT '关联成人乘客ID（儿童/婴儿票必填）';

CREATE INDEX idx_passengers_linked_adult ON passengers (linked_adult_id);
