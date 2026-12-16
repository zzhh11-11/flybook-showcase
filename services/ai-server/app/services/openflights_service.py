"""
OpenFlights 中国民航数据加载器。
在 AI Service 启动时加载静态 CSV 数据，提供查询接口。
"""

import csv
import os
import random
import logging
from typing import Optional
from dataclasses import dataclass

from app.config import settings

logger = logging.getLogger(__name__)


@dataclass
class AirportInfo:
    code: str
    name_cn: str
    name_en: str
    city_cn: str
    latitude: float
    longitude: float
    timezone: int


@dataclass
class AirlineInfo:
    code: str
    name_cn: str
    name_en: str
    country: str


@dataclass
class RouteInfo:
    airline: str
    from_code: str
    to_code: str
    duration_minutes: int


class OpenFlightsLoader:
    """
    加载并提供中国民航数据查询。
    用法:
        loader = OpenFlightsLoader()
        loader.load()  # 加载所有 CSV
        airport = loader.get_airport("PEK")
        duration = loader.get_duration("PEK", "SHA", default=135)
    """

    def __init__(self, data_dir: Optional[str] = None):
        self.data_dir = data_dir or settings.data_dir
        self._airports: dict[str, AirportInfo] = {}
        self._airlines: dict[str, AirlineInfo] = {}
        self._routes: list[RouteInfo] = []
        self._routes_index: dict[tuple[str, str], list[RouteInfo]] = {}
        self._aircraft_types: list[str] = []
        self._loaded = False

    def load(self) -> bool:
        """加载所有 CSV 文件。返回是否成功。"""
        # 加载各个 CSV
        airports_ok = self._load_airports()
        airlines_ok = self._load_airlines()
        routes_ok = self._load_routes()
        planes_ok = self._load_planes()

        self._loaded = airports_ok and routes_ok
        return self._loaded

    def is_loaded(self) -> bool:
        return self._loaded

    def get_airport(self, code: str) -> Optional[AirportInfo]:
        return self._airports.get(code.upper())

    def get_airports(self) -> dict[str, AirportInfo]:
        return self._airports

    def get_airline(self, code: str) -> Optional[AirlineInfo]:
        return self._airlines.get(code.upper())

    def get_airlines(self) -> dict[str, AirlineInfo]:
        return self._airlines

    def get_routes(self, from_code: str, to_code: str) -> list[RouteInfo]:
        return self._routes_index.get(
            (from_code.upper(), to_code.upper()), [])

    def get_duration(self, from_code: str, to_code: str, default: int = 135) -> int:
        """获取航线飞行时长，如果不存在返回默认值"""
        routes = self.get_routes(from_code, to_code)
        if routes:
            return routes[0].duration_minutes
        return default

    def get_city_name(self, iata_code: str) -> Optional[str]:
        """获取机场所在城市中文名"""
        airport = self.get_airport(iata_code)
        return airport.city_cn if airport else None

    def get_random_aircraft_type(self) -> str:
        """随机获取一个机型代码"""
        if self._aircraft_types:
            return random.choice(self._aircraft_types)
        return "B738"

    def _load_airports(self) -> bool:
        """读取 airports_cn.csv，按 IATA 码索引"""
        filepath = os.path.join(self.data_dir, "airports_cn.csv")
        if not os.path.exists(filepath):
            logger.warning("机场数据文件不存在: %s", filepath)
            return False

        try:
            with open(filepath, "r", encoding="utf-8") as f:
                reader = csv.DictReader(f)
                count = 0
                for row in reader:
                    code = row.get("code", "").strip().upper()
                    if not code:
                        continue
                    try:
                        airport = AirportInfo(
                            code=code,
                            name_cn=row.get("name_cn", ""),
                            name_en=row.get("name_en", ""),
                            city_cn=row.get("city_cn", ""),
                            latitude=float(row.get("latitude", 0)),
                            longitude=float(row.get("longitude", 0)),
                            timezone=int(row.get("timezone", 8)),
                        )
                        self._airports[code] = airport
                        count += 1
                    except (ValueError, TypeError):
                        logger.warning("解析机场行失败: %s", row)
                logger.info("已加载 %d 个机场", count)
            return True
        except Exception as e:
            logger.warning("加载机场数据失败: %s", e)
            return False

    def _load_airlines(self) -> bool:
        """读取 airlines_cn.csv，按 IATA 码索引"""
        filepath = os.path.join(self.data_dir, "airlines_cn.csv")
        if not os.path.exists(filepath):
            logger.warning("航司数据文件不存在: %s", filepath)
            return False

        try:
            with open(filepath, "r", encoding="utf-8") as f:
                reader = csv.DictReader(f)
                count = 0
                for row in reader:
                    code = row.get("code", "").strip().upper()
                    if not code:
                        continue
                    airline = AirlineInfo(
                        code=code,
                        name_cn=row.get("name_cn", ""),
                        name_en=row.get("name_en", ""),
                        country=row.get("country", ""),
                    )
                    self._airlines[code] = airline
                    count += 1
                logger.info("已加载 %d 家航司", count)
            return True
        except Exception as e:
            logger.warning("加载航司数据失败: %s", e)
            return False

    def _load_routes(self) -> bool:
        """读取 routes_cn.csv，构建双向索引：(from, to) -> [RouteInfo, ...]"""
        filepath = os.path.join(self.data_dir, "routes_cn.csv")
        if not os.path.exists(filepath):
            logger.warning("航线数据文件不存在: %s", filepath)
            return False

        try:
            with open(filepath, "r", encoding="utf-8") as f:
                reader = csv.DictReader(f)
                count = 0
                for row in reader:
                    airline = row.get("airline", "").strip().upper()
                    from_code = row.get("from", "").strip().upper()
                    to_code = row.get("to", "").strip().upper()
                    if not airline or not from_code or not to_code:
                        continue
                    try:
                        duration = int(row.get("duration_minutes", 0))
                    except (ValueError, TypeError):
                        duration = 0
                    route = RouteInfo(
                        airline=airline,
                        from_code=from_code,
                        to_code=to_code,
                        duration_minutes=duration,
                    )
                    self._routes.append(route)

                    # 双向索引：支持 from -> to 查询
                    key = (from_code, to_code)
                    if key not in self._routes_index:
                        self._routes_index[key] = []
                    self._routes_index[key].append(route)

                    count += 1
                logger.info("已加载 %d 条航线", count)
            return True
        except Exception as e:
            logger.warning("加载航线数据失败: %s", e)
            return False

    def _load_planes(self) -> bool:
        """读取 planes_cn.csv，收集所有机型代码到列表"""
        filepath = os.path.join(self.data_dir, "planes_cn.csv")
        if not os.path.exists(filepath):
            logger.warning("机型数据文件不存在: %s", filepath)
            return False

        try:
            with open(filepath, "r", encoding="utf-8") as f:
                reader = csv.DictReader(f)
                count = 0
                for row in reader:
                    code = row.get("code", "").strip()
                    if code:
                        self._aircraft_types.append(code)
                        count += 1
                logger.info("已加载 %d 个机型", count)
            return True
        except Exception as e:
            logger.warning("加载机型数据失败: %s", e)
            return False


# 全局单例
_loader: Optional[OpenFlightsLoader] = None


def get_loader() -> OpenFlightsLoader:
    """获取全局单例"""
    global _loader
    if _loader is None:
        _loader = OpenFlightsLoader()
        _loader.load()
    return _loader
