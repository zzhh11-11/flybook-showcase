package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.AircraftRequest;
import com.flight.entity.Aircraft;
import com.flight.entity.Flight;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AircraftMapper;
import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class AircraftService {

    private final AircraftMapper aircraftMapper;
    private final FlightMapper flightMapper;
    private static final int MAX_PAGE_SIZE = 200;

    @Transactional(readOnly = true)
    @Cacheable(value = "aircraftList", key = "#keyword + '_' + #page + '_' + #size")
    public Page<Aircraft> list(String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<Aircraft> wrapper = new LambdaQueryWrapper<Aircraft>()
                .orderByAsc(Aircraft::getCode);

        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim().toUpperCase(Locale.ROOT);
            wrapper.and(w -> w.like(Aircraft::getCode, k)
                    .or().like(Aircraft::getManufacturer, k)
                    .or().like(Aircraft::getModel, k));
        }
        return aircraftMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "allAircraft", key = "'simple'")
    public List<Aircraft> listAll() {
        return aircraftMapper.selectList(
                new LambdaQueryWrapper<Aircraft>().orderByAsc(Aircraft::getCode));
    }

    /**
     * 获取机型统计数据：总机型数、各机型关联航班数等。
     * <p>
     * Flight.aircraftType 存储的是机型代码（String），通过该字段关联机型。
     * 一次查询全部航班并按 aircraftType 分组计数，避免 N+1 查询。
     *
     * @return 机型统计列表，每项包含机型基础信息与关联航班数
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getStats() {
        List<Aircraft> aircraftList = aircraftMapper.selectList(
                new LambdaQueryWrapper<Aircraft>().orderByAsc(Aircraft::getCode));
        if (aircraftList.isEmpty()) {
            return new ArrayList<>();
        }

        // 一次查询所有航班的 aircraftType，按机型代码分组计数
        List<Flight> flights = flightMapper.selectList(
                new LambdaQueryWrapper<Flight>().select(Flight::getAircraftType));
        Map<String, Long> flightCountByCode = new LinkedHashMap<>();
        for (Flight f : flights) {
            if (f == null) {
                continue;
            }
            if (f.getAircraftType() != null && !f.getAircraftType().isBlank()) {
                flightCountByCode.merge(f.getAircraftType(), 1L, Long::sum);
            }
        }

        List<Map<String, Object>> result = new ArrayList<>(aircraftList.size());
        for (Aircraft a : aircraftList) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", a.getCode());
            item.put("manufacturer", a.getManufacturer());
            item.put("model", a.getModel());
            item.put("category", a.getCategory());
            item.put("economy_seats", a.getEconomySeats());
            item.put("business_seats", a.getBusinessSeats());
            item.put("first_seats", a.getFirstSeats());
            item.put("flight_count", flightCountByCode.getOrDefault(a.getCode(), 0L));
            result.add(item);
        }
        return result;
    }

    @Transactional
    @CacheEvict(value = {"aircraftList", "allAircraft"}, allEntries = true)
    public Aircraft create(AircraftRequest req) {
        String code = req.getCode();
        String manufacturer = req.getManufacturer();
        String model = req.getModel();
        String category = req.getCategory();
        Integer economySeats = req.getEconomySeats();
        Integer businessSeats = req.getBusinessSeats();
        Integer firstSeats = req.getFirstSeats();
        Integer maxRangeKm = req.getMaxRangeKm();
        Integer cruiseSpeedKmh = req.getCruiseSpeedKmh();
        if (code == null || code.isBlank()) {
            throw new BadRequestException("机型代码不能为空");
        }
        String upperCode = code.trim().toUpperCase(Locale.ROOT);
        if (aircraftMapper.selectCount(new LambdaQueryWrapper<Aircraft>().eq(Aircraft::getCode, upperCode)) > 0) {
            throw new BadRequestException("机型代码 " + upperCode + " 已存在");
        }

        Aircraft a = new Aircraft();
        a.setCode(upperCode);
        a.setManufacturer(manufacturer != null ? manufacturer.trim() : "");
        a.setModel(model != null ? model.trim() : "");
        a.setCategory(category != null ? category.trim().toUpperCase(Locale.ROOT) : "NARROW_BODY");
        a.setEconomySeats(economySeats != null ? economySeats : 0);
        a.setBusinessSeats(businessSeats != null ? businessSeats : 0);
        a.setFirstSeats(firstSeats != null ? firstSeats : 0);
        a.setMaxRangeKm(maxRangeKm);
        a.setCruiseSpeedKmh(cruiseSpeedKmh);
        a.setCreatedAt(LocalDateTime.now());
        aircraftMapper.insert(a);
        log.info("Aircraft created: code={}, model={}", upperCode, model);
        return a;
    }

    @Transactional
    @CacheEvict(value = {"aircraftList", "allAircraft"}, allEntries = true)
    public Aircraft update(Long id, AircraftRequest req) {
        String code = req.getCode();
        String manufacturer = req.getManufacturer();
        String model = req.getModel();
        String category = req.getCategory();
        Integer economySeats = req.getEconomySeats();
        Integer businessSeats = req.getBusinessSeats();
        Integer firstSeats = req.getFirstSeats();
        Integer maxRangeKm = req.getMaxRangeKm();
        Integer cruiseSpeedKmh = req.getCruiseSpeedKmh();
        Aircraft a = aircraftMapper.selectById(id);
        if (a == null) {
            throw new ResourceNotFoundException("机型");
        }

        if (code != null && !code.isBlank()) {
            String upperCode = code.trim().toUpperCase(Locale.ROOT);
            if (!upperCode.equals(a.getCode())) {
                if (aircraftMapper.selectCount(new LambdaQueryWrapper<Aircraft>()
                        .eq(Aircraft::getCode, upperCode).ne(Aircraft::getId, id)) > 0) {
                    throw new BadRequestException("机型代码 " + upperCode + " 已存在");
                }
                a.setCode(upperCode);
            }
        }
        if (manufacturer != null && !manufacturer.isBlank()) {
            a.setManufacturer(manufacturer.trim());
        }
        if (model != null && !model.isBlank()) {
            a.setModel(model.trim());
        }
        if (category != null && !category.isBlank()) {
            a.setCategory(category.trim().toUpperCase(Locale.ROOT));
        }
        if (economySeats != null) {
            a.setEconomySeats(economySeats);
        }
        if (businessSeats != null) {
            a.setBusinessSeats(businessSeats);
        }
        if (firstSeats != null) {
            a.setFirstSeats(firstSeats);
        }
        if (maxRangeKm != null) {
            a.setMaxRangeKm(maxRangeKm);
        }
        if (cruiseSpeedKmh != null) {
            a.setCruiseSpeedKmh(cruiseSpeedKmh);
        }

        aircraftMapper.updateById(a);
        log.info("Aircraft updated: id={}, code={}", id, a.getCode());
        return a;
    }

    @Transactional
    @CacheEvict(value = {"aircraftList", "allAircraft"}, allEntries = true)
    public void delete(Long id) {
        Aircraft a = aircraftMapper.selectById(id);
        if (a == null) {
            throw new ResourceNotFoundException("机型");
        }
        // 关联航班检查：Flight.aircraftType 存储机型代码，存在关联航班时禁止删除
        long relatedFlights = flightMapper.selectCount(
                new LambdaQueryWrapper<Flight>().eq(Flight::getAircraftType, a.getCode()));
        if (relatedFlights > 0) {
            throw new IllegalStateException("该机型关联 " + relatedFlights + " 个航班，无法删除");
        }
        aircraftMapper.deleteById(id);
        log.info("Aircraft deleted: id={}, code={}", id, a.getCode());
    }
}