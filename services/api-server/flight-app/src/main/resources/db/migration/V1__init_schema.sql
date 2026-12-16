CREATE TABLE users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    password VARCHAR(255) NOT NULL,
    real_name VARCHAR(50),
    id_card VARCHAR(18),
    phone VARCHAR(20),
    email VARCHAR(100),
    role VARCHAR(10) DEFAULT 'USER',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    miles INT DEFAULT 0 COMMENT '累计里程数',
    member_level VARCHAR(20) DEFAULT 'BRONZE' COMMENT '会员等级 BRONZE/SILVER/GOLD/PLATINUM',
    oauth_provider VARCHAR(20) COMMENT 'OAuth 提供商：github',
    oauth_id VARCHAR(100) COMMENT 'OAuth 提供商用户ID'
);

CREATE TABLE airlines (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(10) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    logo_url VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE airports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(10) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    city VARCHAR(50) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE flights (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flight_no VARCHAR(20) NOT NULL,
    airline_id BIGINT NOT NULL,
    departure_airport_id BIGINT NOT NULL,
    arrival_airport_id BIGINT NOT NULL,
    departure_time TIMESTAMP NOT NULL,
    arrival_time TIMESTAMP NOT NULL,
    duration_minutes INT NOT NULL,
    status VARCHAR(20) DEFAULT 'NORMAL',
    punctuality_rate DECIMAL(5,2),
    aircraft_type VARCHAR(50),
    is_direct BOOLEAN DEFAULT TRUE,
    luggage_allowance INT DEFAULT 20,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE cabin_classes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flight_id BIGINT NOT NULL,
    name VARCHAR(20) NOT NULL,
    price_multiplier DECIMAL(5,2) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE seats (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flight_id BIGINT NOT NULL,
    cabin_class_id BIGINT NOT NULL,
    seat_no VARCHAR(10) NOT NULL,
    row_no INT NOT NULL,
    col_no INT NOT NULL,
    is_window BOOLEAN DEFAULT FALSE,
    is_aisle BOOLEAN DEFAULT FALSE,
    is_emergency_exit BOOLEAN DEFAULT FALSE,
    status VARCHAR(20) DEFAULT 'AVAILABLE',
    price DECIMAL(10,2) NOT NULL,
    version INT DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_flight_seat (flight_id, seat_no)
);

CREATE TABLE orders (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_no VARCHAR(32) NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    flight_id BIGINT NOT NULL,
    seat_id BIGINT NOT NULL,
    passenger_name VARCHAR(50) NOT NULL,
    passenger_id_card VARCHAR(18) NOT NULL,
    passenger_phone VARCHAR(20),
    ticket_type VARCHAR(10) DEFAULT 'ADULT',
    price DECIMAL(10,2) NOT NULL,
    status VARCHAR(20) DEFAULT 'PENDING',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    paid_at TIMESTAMP,
    refunded_at TIMESTAMP,
    group_order_no VARCHAR(32) COMMENT '多乘客组号，同组订单共享'
);

CREATE TABLE change_refunds (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    type VARCHAR(10) NOT NULL COMMENT 'REFUND or CHANGE',
    original_amount DECIMAL(10,2) NOT NULL,
    fee DECIMAL(10,2) NOT NULL,
    refund_amount DECIMAL(10,2) COMMENT '实际退款金额',
    new_order_id BIGINT COMMENT '改签后的新订单ID',
    reason VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE waiting_queue (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flight_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    cabin_class_id BIGINT,
    status VARCHAR(20) DEFAULT 'WAITING' COMMENT 'WAITING / NOTIFIED / BOOKED / EXPIRED',
    position INT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    notified_at TIMESTAMP,
    expire_at TIMESTAMP
);

CREATE TABLE search_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    from_code VARCHAR(10),
    to_code VARCHAR(10),
    flight_no VARCHAR(20),
    search_date DATE NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Indexes for JOIN and filter performance
CREATE INDEX idx_flights_airline_id ON flights(airline_id);
CREATE INDEX idx_flights_departure_airport_id ON flights(departure_airport_id);
CREATE INDEX idx_flights_arrival_airport_id ON flights(arrival_airport_id);
CREATE INDEX idx_seats_flight_id ON seats(flight_id);
CREATE INDEX idx_seats_cabin_class_id ON seats(cabin_class_id);
CREATE INDEX idx_seats_status ON seats(status);
CREATE INDEX idx_orders_user_id ON orders(user_id);
CREATE INDEX idx_orders_flight_id ON orders(flight_id);
CREATE INDEX idx_orders_status ON orders(status);
CREATE INDEX idx_orders_group_order_no ON orders(group_order_no);
CREATE INDEX idx_cabin_classes_flight_id ON cabin_classes(flight_id);
CREATE INDEX idx_change_refunds_order_id ON change_refunds(order_id);
CREATE INDEX idx_waiting_queue_flight_id ON waiting_queue(flight_id);
CREATE INDEX idx_waiting_queue_user_id ON waiting_queue(user_id);

CREATE TABLE notifications (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    type VARCHAR(30) NOT NULL COMMENT 'FLIGHT_DELAY / FLIGHT_CANCEL / SYSTEM',
    title VARCHAR(200) NOT NULL,
    content TEXT,
    related_order_id BIGINT,
    related_flight_id BIGINT,
    is_read BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_notifications_user_id ON notifications(user_id);
CREATE INDEX idx_notifications_user_read ON notifications(user_id, is_read);

-- Foreign key constraints (H2-compatible syntax)
ALTER TABLE flights ADD FOREIGN KEY (airline_id) REFERENCES airlines(id);
ALTER TABLE flights ADD FOREIGN KEY (departure_airport_id) REFERENCES airports(id);
ALTER TABLE flights ADD FOREIGN KEY (arrival_airport_id) REFERENCES airports(id);
ALTER TABLE seats ADD FOREIGN KEY (flight_id) REFERENCES flights(id);
ALTER TABLE seats ADD FOREIGN KEY (cabin_class_id) REFERENCES cabin_classes(id);
ALTER TABLE orders ADD FOREIGN KEY (user_id) REFERENCES users(id);
ALTER TABLE orders ADD FOREIGN KEY (flight_id) REFERENCES flights(id);
ALTER TABLE orders ADD FOREIGN KEY (seat_id) REFERENCES seats(id);
ALTER TABLE change_refunds ADD FOREIGN KEY (order_id) REFERENCES orders(id);
ALTER TABLE cabin_classes ADD FOREIGN KEY (flight_id) REFERENCES flights(id);
ALTER TABLE waiting_queue ADD FOREIGN KEY (flight_id) REFERENCES flights(id);
ALTER TABLE waiting_queue ADD FOREIGN KEY (user_id) REFERENCES users(id);
ALTER TABLE search_history ADD FOREIGN KEY (user_id) REFERENCES users(id);

-- Audit logs for admin operations
-- Note: FK constraints for audit_logs.user_id and change_refunds.new_order_id are
-- intentionally not added here. They are added in V20 to handle edge cases properly:
--   - audit_logs.user_id uses ON DELETE SET NULL (user may be deleted)
--   - change_refunds.new_order_id uses ON DELETE SET NULL (new order may not exist yet)
CREATE TABLE audit_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT,
    username VARCHAR(50),
    action VARCHAR(50) NOT NULL COMMENT 'CREATE / UPDATE / DELETE / LOGIN / EXPORT',
    target_type VARCHAR(50) COMMENT 'Flight / Order / User',
    target_id BIGINT,
    detail TEXT,
    ip_address VARCHAR(45),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_audit_logs_created_at ON audit_logs(created_at);
CREATE INDEX idx_audit_logs_user_id ON audit_logs(user_id);

-- Segmented inventory for concurrent seat booking
CREATE TABLE flight_inventory_segments (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flight_id BIGINT NOT NULL,
    cabin_class_id BIGINT NOT NULL,
    segment_no VARCHAR(20) NOT NULL COMMENT '段编号：FRONT/BACK',
    total_seats INT NOT NULL DEFAULT 0,
    available_seats INT NOT NULL DEFAULT 0,
    version INT DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_flight_cabin_segment (flight_id, cabin_class_id, segment_no)
);
CREATE INDEX idx_inventory_flight ON flight_inventory_segments(flight_id);

-- Payment records for multi-channel payment gateway
CREATE TABLE payment_records (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    amount DECIMAL(10,2) NOT NULL,
    channel VARCHAR(20) NOT NULL COMMENT 'ALIPAY / WECHAT / MOCK',
    status VARCHAR(20) DEFAULT 'PENDING' COMMENT 'PENDING / SUCCESS / FAILED / REFUNDED',
    transaction_no VARCHAR(64) COMMENT '外部交易号',
    channel_order_id VARCHAR(64) COMMENT '渠道订单号',
    paid_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_payment_records_order ON payment_records(order_id);
CREATE INDEX idx_payment_records_user ON payment_records(user_id);
