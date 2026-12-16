package com.flight.service;

import com.flight.entity.Airport;
import com.flight.mapper.AirportMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 机场数据全量内存化服务。
 *
 * <p>188个机场总数据量不足10KB，系统启动时一次性加载到内存Map，
 * 所有机场名称、城市名的转换都在内存完成，彻底消除数据库查询。</p>
 *
 * <p>替代原先 {@code PricingService.findAirport()} 的 {@code @Cacheable} 懒加载方案，
 * 避免首次查询时的DB round-trip。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AirportCacheService {

    private final AirportMapper airportMapper;

    /** 三字码 → Airport，线程安全 */
    private final Map<String, Airport> codeMap = new ConcurrentHashMap<>();
    /** ID → Airport，线程安全 */
    private final Map<Long, Airport> idMap = new ConcurrentHashMap<>();

    /**
     * 系统启动时全量加载机场数据到内存。
     */
    @PostConstruct
    public void init() {
        try {
            List<Airport> airports = airportMapper.selectList(null);
            for (Airport a : airports) {
                if (a.getCode() != null) {
                    codeMap.put(a.getCode().toUpperCase(Locale.ROOT), a);
                }
                if (a.getId() != null) {
                    idMap.put(a.getId(), a);
                }
            }
            log.info("AirportCacheService: loaded {} airports into memory", airports.size());
        } catch (Exception e) {
            log.error("AirportCacheService: failed to load airports", e);
        }
    }

    /**
     * 按三字码查询机场（O(1) 内存查询，无DB访问）。
     */
    public Airport getByCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return codeMap.get(code.toUpperCase(Locale.ROOT));
    }

    /**
     * 按 ID 查询机场（O(1) 内存查询，无DB访问）。
     */
    public Airport getById(Long id) {
        if (id == null) {
            return null;
        }
        return idMap.get(id);
    }

    /**
     * 批量按 ID 查询机场（O(n) 内存查询，无DB访问）。
     * 返回不可变Map，调用方可安全使用。
     */
    public Map<Long, Airport> getByIds(java.util.Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, Airport> result = new java.util.HashMap<>(ids.size() * 2);
        for (Long id : ids) {
            Airport a = idMap.get(id);
            if (a != null) {
                result.put(id, a);
            }
        }
        return result;
    }

    /**
     * 获取全量机场列表。
     */
    public List<Airport> getAll() {
        return List.copyOf(codeMap.values());
    }

    /**
     * 手动刷新缓存（管理接口调用）。
     */
    public void refresh() {
        codeMap.clear();
        idMap.clear();
        init();
    }
}