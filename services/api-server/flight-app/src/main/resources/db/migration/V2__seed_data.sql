-- Airlines
INSERT IGNORE INTO airlines (code, name) VALUES ('CA', '中国国航');
INSERT IGNORE INTO airlines (code, name) VALUES ('MU', '东方航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('CZ', '南方航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('HU', '海南航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('3U', '四川航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('MF', '厦门航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('ZH', '深圳航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('SC', '山东航空');

-- Additional airlines (merged from data.sql)
INSERT IGNORE INTO airlines (code, name) VALUES ('GS', '天津航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('HO', '吉祥航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('FM', '上海航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('9C', '春秋航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('GJ', '长龙航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('QW', '青岛航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('KY', '昆明航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('JD', '首都航空');

-- Airports
INSERT IGNORE INTO airports (code, name, city) VALUES ('PEK', '北京首都国际机场', '北京');
INSERT IGNORE INTO airports (code, name, city) VALUES ('SHA', '上海虹桥国际机场', '上海');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CAN', '广州白云国际机场', '广州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('SZX', '深圳宝安国际机场', '深圳');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CTU', '成都双流国际机场', '成都');
INSERT IGNORE INTO airports (code, name, city) VALUES ('HGH', '杭州萧山国际机场', '杭州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('WUH', '武汉天河国际机场', '武汉');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CKG', '重庆江北国际机场', '重庆');
INSERT IGNORE INTO airports (code, name, city) VALUES ('XIY', '西安咸阳国际机场', '西安');
INSERT IGNORE INTO airports (code, name, city) VALUES ('KMG', '昆明长水国际机场', '昆明');

-- Additional airports (merged from data.sql)
INSERT IGNORE INTO airports (code, name, city) VALUES ('PKX', '北京大兴国际机场', '北京');
INSERT IGNORE INTO airports (code, name, city) VALUES ('PVG', '上海浦东国际机场', '上海');
INSERT IGNORE INTO airports (code, name, city) VALUES ('TFU', '成都天府国际机场', '成都');
INSERT IGNORE INTO airports (code, name, city) VALUES ('NKG', '南京禄口国际机场', '南京');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CSX', '长沙黄花国际机场', '长沙');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CGO', '郑州新郑国际机场', '郑州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('SYX', '三亚凤凰国际机场', '三亚');
INSERT IGNORE INTO airports (code, name, city) VALUES ('TAO', '青岛胶东国际机场', '青岛');
INSERT IGNORE INTO airports (code, name, city) VALUES ('DLC', '大连周水子国际机场', '大连');
INSERT IGNORE INTO airports (code, name, city) VALUES ('XMN', '厦门高崎国际机场', '厦门');
