/**
 * Display-layer localization for data entities (airline / city / airport).
 *
 * Entity names (airlineName, departureCity, arrivalCity, departureAirportName,
 * arrivalAirportName) are served by the backend straight from the database and
 * are always Chinese. The backend has no language dimension and its L1/L2 caches
 * are keyed without language, so translating server-side would pollute the
 * caches. Instead we translate here, at the presentation layer, keyed by the
 * stable IATA codes carried on every VO (airlineCode / departureAirportCode /
 * arrivalAirportCode; OrderVO derives the airline code from the flight number).
 *
 * English values mirror the authoritative `openflights/airports_cn.csv`
 * (`name_en`) and `airlines_cn.csv` (`name_en`); the remaining airlines and all
 * cities use their standard English names.
 *
 * This module is pure data + pure functions (no React); the reactive wrapper is
 * `hooks/useEntityLocalization.ts`.
 */

export const AIRLINE_NAME_EN: Record<string, string> = {
  '3U': 'Sichuan Airlines',
  '7C': 'Jeju Air',
  '8L': 'Lucky Air',
  '9C': 'Spring Airlines',
  '9D': 'Genghis Khan Airlines',
  '9H': 'Changan Airlines',
  A6: 'Hunan Airlines',
  AK: 'AirAsia',
  AQ: '9 Air',
  BX: 'Air Busan',
  CA: 'Air China',
  CZ: 'China Southern Airlines',
  DR: 'Ruili Airlines',
  DZ: 'Donghai Airlines',
  EJ: 'EJ Air',
  EU: 'Chengdu Airlines',
  FD: 'Thai AirAsia',
  FM: 'Shanghai Airlines',
  FU: 'Fuzhou Airlines',
  G5: 'China Express Airlines',
  GJ: 'Loong Air',
  GS: 'Tianjin Airlines',
  GT: 'Air Guilin',
  GX: 'GX Airlines',
  GY: 'Colorful Guizhou Airlines',
  GZ: 'Guangxi Airlines',
  H9: 'Himalaya Airlines',
  HB: 'Greater Bay Airlines',
  HO: 'Juneyao Airlines',
  HU: 'Hainan Airlines',
  JD: 'Beijing Capital Airlines',
  KN: 'China United Airlines',
  KY: 'Kunming Airlines',
  LT: 'Longjiang Airlines',
  MF: 'Xiamen Airlines',
  MR: 'Hunnu Air',
  MU: 'China Eastern Airlines',
  NS: 'Hebei Airlines',
  OQ: 'Chongqing Airlines',
  PN: 'West Air',
  QW: 'Qingdao Airlines',
  RS: 'Air Seoul',
  RY: 'Jiangxi Airlines',
  SC: 'Shandong Airlines',
  TV: 'Tibet Airlines',
  TW: "T'way Air",
  UO: 'Hong Kong Express',
  UQ: 'Urumqi Air',
  Y8: 'Suparna Airlines',
  ZH: 'Shenzhen Airlines',
};

/** Chinese city name -> English city name. Values come from the CSV `city_cn`. */
export const CITY_NAME_EN: Record<string, string> = {
  北京: 'Beijing',
  上海: 'Shanghai',
  广州: 'Guangzhou',
  深圳: 'Shenzhen',
  成都: 'Chengdu',
  杭州: 'Hangzhou',
  武汉: 'Wuhan',
  重庆: 'Chongqing',
  西安: "Xi'an",
  昆明: 'Kunming',
  南京: 'Nanjing',
  长沙: 'Changsha',
  郑州: 'Zhengzhou',
  三亚: 'Sanya',
  青岛: 'Qingdao',
  大连: 'Dalian',
  厦门: 'Xiamen',
  贵阳: 'Guiyang',
  兰州: 'Lanzhou',
  沈阳: 'Shenyang',
  天津: 'Tianjin',
  济南: 'Jinan',
  丽江: 'Lijiang',
  乌鲁木齐: 'Urumqi',
  哈尔滨: 'Harbin',
  呼和浩特: 'Hohhot',
  宁波: 'Ningbo',
  海口: 'Haikou',
  揭阳: 'Jieyang',
  西双版纳: 'Xishuangbanna',
  敦煌: 'Dunhuang',
  拉萨: 'Lhasa',
};

/** Airport IATA code -> English airport name (from `airports_cn.csv` name_en). */
export const AIRPORT_NAME_EN: Record<string, string> = {
  PEK: 'Beijing Capital International Airport',
  SHA: 'Shanghai Hongqiao International Airport',
  CAN: 'Guangzhou Baiyun International Airport',
  SZX: 'Shenzhen Baoan International Airport',
  CTU: 'Chengdu Shuangliu International Airport',
  HGH: 'Hangzhou Xiaoshan International Airport',
  WUH: 'Wuhan Tianhe International Airport',
  CKG: 'Chongqing Jiangbei International Airport',
  XIY: "Xi'an Xianyang International Airport",
  KMG: 'Kunming Changshui International Airport',
  PKX: 'Beijing Daxing International Airport',
  TFU: 'Chengdu Tianfu International Airport',
  PVG: 'Shanghai Pudong International Airport',
  NKG: 'Nanjing Lukou International Airport',
  CSX: 'Changsha Huanghua International Airport',
  CGO: 'Zhengzhou Xinzheng International Airport',
  SYX: 'Sanya Phoenix International Airport',
  TAO: 'Qingdao Jiaodong International Airport',
  DLC: 'Dalian Zhoushuizi International Airport',
  XMN: 'Xiamen Gaoqi International Airport',
  KWE: 'Guiyang Longdongbao International Airport',
  LHW: 'Lanzhou Zhongchuan International Airport',
  SHE: 'Shenyang Taoxian International Airport',
  TSN: 'Tianjin Binhai International Airport',
  TNA: 'Jinan Yaoqiang International Airport',
  LJG: 'Lijiang Sanyi International Airport',
  URC: 'Urumqi Diwopu International Airport',
  HRB: 'Harbin Taiping International Airport',
  HET: 'Hohhot Baita International Airport',
  NGB: 'Ningbo Lishe International Airport',
  HAK: 'Haikou Meilan International Airport',
  SWA: 'Jieyang Chaoshan International Airport',
  JHG: 'Xishuangbanna Gasa International Airport',
  DNH: 'Dunhuang Mogao International Airport',
  LXA: 'Lhasa Gonggar International Airport',
};

/** The subset of VO fields that carry entity names, plus the codes used to key them. */
export interface EntityLocalizable {
  flightNo?: string;
  airlineCode?: string;
  airlineName?: string;
  departureAirportCode?: string;
  departureAirportName?: string;
  departureCity?: string;
  arrivalAirportCode?: string;
  arrivalAirportName?: string;
  arrivalCity?: string;
}

/** Extract a 2-letter IATA airline code from a flight number (e.g. "MF4358" -> "MF"). */
export function airlineCodeFromFlightNo(flightNo?: string): string {
  if (!flightNo) return '';
  const m = flightNo.trim().match(/^([A-Za-z0-9]{2})/);
  return m ? m[1].toUpperCase() : '';
}

export function airlineNameEn(code: string | undefined, fallback: string | undefined): string | undefined {
  if (!code) return fallback;
  return AIRLINE_NAME_EN[code.toUpperCase()] ?? fallback;
}

export function cityNameEn(zh: string | undefined): string | undefined {
  if (!zh) return zh;
  return CITY_NAME_EN[zh] ?? zh;
}

export function airportNameEn(code: string | undefined, fallback: string | undefined): string | undefined {
  if (!code) return fallback;
  return AIRPORT_NAME_EN[code.toUpperCase()] ?? fallback;
}

/**
 * Return a copy of a VO with its entity names translated to English when
 * `isEn` is true. Unknown codes fall back to the original (Chinese) value, so
 * new/unmapped entities degrade gracefully rather than disappearing.
 */
export function localizeEntities<T extends EntityLocalizable>(vo: T, isEn: boolean): T {
  if (!isEn) return vo;
  const airlineCode = vo.airlineCode || airlineCodeFromFlightNo(vo.flightNo);
  return {
    ...vo,
    airlineName: airlineNameEn(airlineCode, vo.airlineName),
    departureCity: cityNameEn(vo.departureCity),
    arrivalCity: cityNameEn(vo.arrivalCity),
    departureAirportName: airportNameEn(vo.departureAirportCode, vo.departureAirportName),
    arrivalAirportName: airportNameEn(vo.arrivalAirportCode, vo.arrivalAirportName),
  };
}
