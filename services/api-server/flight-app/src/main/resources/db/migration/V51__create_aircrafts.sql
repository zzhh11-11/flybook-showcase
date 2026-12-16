-- V51: Aircraft types master table
CREATE TABLE aircrafts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(10) NOT NULL UNIQUE COMMENT 'IATA code, e.g. 320/738/787',
    manufacturer VARCHAR(50) NOT NULL COMMENT 'Airbus / Boeing / COMAC',
    model VARCHAR(50) NOT NULL COMMENT 'A320-200 / 737-800 / C919',
    category VARCHAR(20) NOT NULL DEFAULT 'NARROW_BODY' COMMENT 'NARROW_BODY / WIDE_BODY / REGIONAL',
    economy_seats INT NOT NULL DEFAULT 150 COMMENT 'Standard economy seat count',
    business_seats INT NOT NULL DEFAULT 0 COMMENT 'Standard business seat count',
    first_seats INT NOT NULL DEFAULT 0 COMMENT 'Standard first class seat count',
    max_range_km INT DEFAULT NULL COMMENT 'Maximum range in km',
    cruise_speed_kmh INT DEFAULT NULL COMMENT 'Cruise speed in km/h',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Seed common domestic aircraft types
INSERT INTO aircrafts (code, manufacturer, model, category, economy_seats, business_seats, first_seats, max_range_km, cruise_speed_kmh) VALUES
('320', 'Airbus', 'A320-200', 'NARROW_BODY', 152, 8, 0, 6100, 828),
('321', 'Airbus', 'A321-200', 'NARROW_BODY', 185, 12, 0, 5900, 828),
('319', 'Airbus', 'A319-100', 'NARROW_BODY', 124, 8, 0, 6900, 828),
('332', 'Airbus', 'A330-200', 'WIDE_BODY', 240, 36, 0, 13400, 871),
('333', 'Airbus', 'A330-300', 'WIDE_BODY', 260, 36, 12, 11750, 871),
('350', 'Airbus', 'A350-900', 'WIDE_BODY', 280, 48, 16, 15000, 903),
('738', 'Boeing', '737-800', 'NARROW_BODY', 162, 8, 0, 5765, 842),
('73M', 'Boeing', '737 MAX 8', 'NARROW_BODY', 178, 8, 0, 6570, 842),
('772', 'Boeing', '777-200', 'WIDE_BODY', 280, 42, 14, 13650, 905),
('773', 'Boeing', '777-300ER', 'WIDE_BODY', 310, 48, 16, 13650, 905),
('787', 'Boeing', '787-8', 'WIDE_BODY', 220, 36, 12, 13620, 903),
('789', 'Boeing', '787-9', 'WIDE_BODY', 260, 42, 12, 14140, 903),
('C91', 'COMAC', 'C919', 'NARROW_BODY', 158, 8, 0, 5555, 834),
('ARJ', 'COMAC', 'ARJ21-700', 'REGIONAL', 78, 8, 0, 3700, 720),
('E90', 'Embraer', 'E190', 'REGIONAL', 98, 6, 0, 4537, 829),
('E95', 'Embraer', 'E195-E2', 'REGIONAL', 120, 8, 0, 4800, 833);
