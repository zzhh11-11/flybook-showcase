package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.entity.Airport;
import com.flight.entity.Route;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.RouteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/**
 * 航线管理服务（routes 表，V67 建立）。
 *
 * <p>routes 表是"哪些航线应该有航班"的唯一权威源。本服务提供：
 * 管理端分页筛选 CRUD，以及供消费方（preloader / coverage-fill / 启动预载 /
 * 搜索按需生成）使用的 {@link #listEnabledRoutes()}（带缓存）与
 * {@link #isEnabledRoute(String, String)}（走缓存，无 DB 开销）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RouteService {

    private final RouteMapper routeMapper;
    private final AirportMapper airportMapper;

    private static final int MAX_PAGE_SIZE = 200;

    // ==================================================================
    // 管理端查询
    // ==================================================================

    /**
     * 分页航线列表，支持 fromCode/toCode 精确筛选、enabled 筛选与
     * from/to/code 关键词模糊匹配。排序：priority 降序 → fromCode/toCode 升序。
     */
    @Transactional(readOnly = true)
    public Page<Route> listRoutes(String fromCode, String toCode, Boolean enabled,
                                  String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<Route> wrapper = new LambdaQueryWrapper<Route>()
                .orderByDesc(Route::getPriority)
                .orderByAsc(Route::getFromCode)
                .orderByAsc(Route::getToCode);

        if (fromCode != null && !fromCode.isBlank()) {
            wrapper.eq(Route::getFromCode, fromCode.trim().toUpperCase(Locale.ROOT));
        }
        if (toCode != null && !toCode.isBlank()) {
            wrapper.eq(Route::getToCode, toCode.trim().toUpperCase(Locale.ROOT));
        }
        if (enabled != null) {
            wrapper.eq(Route::getEnabled, enabled);
        }
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim().toUpperCase(Locale.ROOT);
            wrapper.and(w -> w.like(Route::getFromCode, k).or().like(Route::getToCode, k));
        }

        return routeMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
    }

    // ==================================================================
    // 消费方接口（preloader / coverage-fill / 按需生成）
    // ==================================================================

    /**
     * 全部启用航线，按 priority 降序。
     *
     * <p>供定时 preload、coverage-fill、启动预载与种子生成脚本对齐使用。
     * 结果经 Caffeine 缓存（enabledRoutes），管理端写操作即时失效。</p>
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "enabledRoutes", key = "'all'")
    public List<Route> listEnabledRoutes() {
        return routeMapper.selectList(
                new LambdaQueryWrapper<Route>()
                        .eq(Route::getEnabled, true)
                        .orderByDesc(Route::getPriority));
    }

    /**
     * 判断航线是否启用（走 enabledRoutes 缓存，无额外 DB 开销）。
     *
     * <p>供搜索按需生成门卫使用：enabled=0 的航线无既有航班时直接返回空列表
     * （交由前端提示中转方案），不再按需生成新航班。</p>
     */
    public boolean isEnabledRoute(String from, String to) {
        if (from == null || to == null) {
            return false;
        }
        String fromUpper = from.trim().toUpperCase(Locale.ROOT);
        String toUpper = to.trim().toUpperCase(Locale.ROOT);
        return listEnabledRoutes().stream()
                .anyMatch(r -> fromUpper.equals(r.getFromCode()) && toUpper.equals(r.getToCode()));
    }

    // ==================================================================
    // 管理端写操作
    // ==================================================================

    /**
     * 新增航线。code 统一大写；校验 from≠to、两码存在于 airports 表、(from,to) 唯一。
     */
    @Transactional
    @CacheEvict(value = "enabledRoutes", allEntries = true)
    public Route create(String fromCode, String toCode, Boolean enabled,
                        Integer dailyMinFlights, Integer priority) {
        String[] codes = validateAndNormalize(fromCode, toCode);
        String upperFrom = codes[0];
        String upperTo = codes[1];

        Long count = routeMapper.selectCount(
                new LambdaQueryWrapper<Route>()
                        .eq(Route::getFromCode, upperFrom)
                        .eq(Route::getToCode, upperTo));
        if (count > 0) {
            throw new BadRequestException("航线 " + upperFrom + "-" + upperTo + " 已存在");
        }

        Route route = new Route();
        route.setFromCode(upperFrom);
        route.setToCode(upperTo);
        route.setEnabled(enabled == null || enabled);
        route.setDailyMinFlights(dailyMinFlights != null ? dailyMinFlights : 0);
        route.setPriority(priority != null ? priority : 0);
        route.setSource("MANUAL");
        routeMapper.insert(route);

        log.info("Route created: {}-{} enabled={} dailyMinFlights={} priority={}",
                upperFrom, upperTo, route.getEnabled(), route.getDailyMinFlights(), route.getPriority());
        return route;
    }

    /**
     * 编辑航线（enabled / dailyMinFlights / priority；from/to 不可改）。
     */
    @Transactional
    @CacheEvict(value = "enabledRoutes", allEntries = true)
    public Route update(Long id, Boolean enabled, Integer dailyMinFlights, Integer priority) {
        Route route = requireRoute(id);
        if (enabled != null) {
            route.setEnabled(enabled);
        }
        if (dailyMinFlights != null) {
            route.setDailyMinFlights(dailyMinFlights);
        }
        if (priority != null) {
            route.setPriority(priority);
        }
        routeMapper.updateById(route);
        log.info("Route updated: id={}, {}-{}, enabled={}, dailyMinFlights={}, priority={}",
                id, route.getFromCode(), route.getToCode(),
                route.getEnabled(), route.getDailyMinFlights(), route.getPriority());
        return route;
    }

    /** 启停航线（管理页 Switch）。enabled=0 仅停止生成新航班，不影响已有航班与搜索。 */
    @Transactional
    @CacheEvict(value = "enabledRoutes", allEntries = true)
    public void updateStatus(Long id, boolean enabled) {
        Route route = requireRoute(id);
        route.setEnabled(enabled);
        routeMapper.updateById(route);
        log.info("Route status changed: id={}, {}-{} -> enabled={}",
                id, route.getFromCode(), route.getToCode(), enabled);
    }

    /** 调整优先级（管理页行内编辑）。 */
    @Transactional
    @CacheEvict(value = "enabledRoutes", allEntries = true)
    public void updatePriority(Long id, int priority) {
        Route route = requireRoute(id);
        route.setPriority(priority);
        routeMapper.updateById(route);
        log.info("Route priority changed: id={}, {}-{} -> priority={}",
                id, route.getFromCode(), route.getToCode(), priority);
    }

    /** 删除航线（仅移出生成权威源，不级联删除已有航班）。 */
    @Transactional
    @CacheEvict(value = "enabledRoutes", allEntries = true)
    public void delete(Long id) {
        Route route = requireRoute(id);
        routeMapper.deleteById(id);
        log.info("Route deleted: id={}, {}-{}", id, route.getFromCode(), route.getToCode());
    }

    // ==================================================================
    // 内部
    // ==================================================================

    private Route requireRoute(Long id) {
        Route route = routeMapper.selectById(id);
        if (route == null) {
            throw new ResourceNotFoundException("航线");
        }
        return route;
    }

    /**
     * 校验并规范化出发/到达机场码：非空、三字码、from≠to、两码均存在于 airports 表。
     *
     * @return [upperFrom, upperTo]
     */
    private String[] validateAndNormalize(String fromCode, String toCode) {
        if (fromCode == null || fromCode.isBlank()) {
            throw new BadRequestException("出发机场代码不能为空");
        }
        if (toCode == null || toCode.isBlank()) {
            throw new BadRequestException("到达机场代码不能为空");
        }
        String upperFrom = fromCode.trim().toUpperCase(Locale.ROOT);
        String upperTo = toCode.trim().toUpperCase(Locale.ROOT);
        if (upperFrom.equals(upperTo)) {
            throw new BadRequestException("出发与到达机场不能相同");
        }
        for (String code : new String[]{upperFrom, upperTo}) {
            Long exists = airportMapper.selectCount(
                    new LambdaQueryWrapper<Airport>().eq(Airport::getCode, code));
            if (exists == 0) {
                throw new BadRequestException("机场代码 " + code + " 不存在，请先在机场管理中创建");
            }
        }
        return new String[]{upperFrom, upperTo};
    }
}