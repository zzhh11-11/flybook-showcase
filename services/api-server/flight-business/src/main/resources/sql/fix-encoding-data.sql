-- ======================================================================
-- fix-encoding-data.sql
-- ======================================================================
-- 用途：修复数据库中文编码（由 AdminService.fixEncoding 通过
--       @Value("classpath:sql/fix-encoding-data.sql") 加载并逐条执行）。
-- 限制：仅 dev Profile 调用，避免误操作生产数据。
-- 内容：
--   1) 将相关表 CONVERT 为 utf8mb4 字符集，使中文字符可正确存储；
--   2) 重新写入 airlines 与 airports 的中文种子数据。
-- ======================================================================

-- ── 字符集转换（保留在脚本中以便统一维护） ──
ALTER TABLE airports CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
ALTER TABLE airlines CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
ALTER TABLE flights CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
ALTER TABLE cabin_classes CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
ALTER TABLE seats CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ── airlines 中文种子数据 ──
UPDATE airlines SET name = '中国国航' WHERE code = 'CA';
UPDATE airlines SET name = '东方航空' WHERE code = 'MU';
UPDATE airlines SET name = '南方航空' WHERE code = 'CZ';
UPDATE airlines SET name = '海南航空' WHERE code = 'HU';
UPDATE airlines SET name = '四川航空' WHERE code = '3U';
UPDATE airlines SET name = '厦门航空' WHERE code = 'MF';
UPDATE airlines SET name = '深圳航空' WHERE code = 'ZH';
UPDATE airlines SET name = '山东航空' WHERE code = 'SC';
UPDATE airlines SET name = '昆明航空' WHERE code = 'KY';
UPDATE airlines SET name = '长龙航空' WHERE code = 'GJ';
UPDATE airlines SET name = '天津航空' WHERE code = 'GS';
UPDATE airlines SET name = '北部湾航空' WHERE code = 'GX';
UPDATE airlines SET name = '华夏航空' WHERE code = 'G5';
UPDATE airlines SET name = '吉祥航空' WHERE code = 'HO';
UPDATE airlines SET name = '春秋航空' WHERE code = '9C';

-- ── airports 中文种子数据 ──
UPDATE airports SET name = '北京首都国际机场', city = '北京' WHERE code = 'PEK';
UPDATE airports SET name = '上海虹桥国际机场', city = '上海' WHERE code = 'SHA';
UPDATE airports SET name = '广州白云国际机场', city = '广州' WHERE code = 'CAN';
UPDATE airports SET name = '深圳宝安国际机场', city = '深圳' WHERE code = 'SZX';
UPDATE airports SET name = '成都双流国际机场', city = '成都' WHERE code = 'CTU';
UPDATE airports SET name = '杭州萧山国际机场', city = '杭州' WHERE code = 'HGH';
UPDATE airports SET name = '武汉天河国际机场', city = '武汉' WHERE code = 'WUH';
UPDATE airports SET name = '重庆江北国际机场', city = '重庆' WHERE code = 'CKG';
UPDATE airports SET name = '西安咸阳国际机场', city = '西安' WHERE code = 'XIY';
UPDATE airports SET name = '昆明长水国际机场', city = '昆明' WHERE code = 'KMG';
UPDATE airports SET name = '天津滨海国际机场', city = '天津' WHERE code = 'TSN';
UPDATE airports SET name = '青岛胶东国际机场', city = '青岛' WHERE code = 'TAO';
UPDATE airports SET name = '厦门高崎国际机场', city = '厦门' WHERE code = 'XMN';
UPDATE airports SET name = '南宁吴圩国际机场', city = '南宁' WHERE code = 'NNG';
UPDATE airports SET name = '桂林两江国际机场', city = '桂林' WHERE code = 'KWL';
UPDATE airports SET name = '沈阳桃仙国际机场', city = '沈阳' WHERE code = 'SHE';
UPDATE airports SET name = '郑州新郑国际机场', city = '郑州' WHERE code = 'CGO';
