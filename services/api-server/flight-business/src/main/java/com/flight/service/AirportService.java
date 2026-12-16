package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class AirportService {

    private final AirportMapper airportMapper;
    private final FlightMapper flightMapper;

    private static final int MAX_PAGE_SIZE = 200;

    /**
     * Paginated airport list with optional keyword search.
     * Searches by code, name, or city (case-insensitive partial match).
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "airportList", key = "#keyword + '_' + #page + '_' + #size")
    public Page<Airport> listAirports(String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<Airport> wrapper = new LambdaQueryWrapper<Airport>()
                .orderByAsc(Airport::getCode);

        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim().toUpperCase(Locale.ROOT);
            wrapper.and(w -> w.like(Airport::getCode, k)
                    .or()
                    .like(Airport::getName, k)
                    .or()
                    .like(Airport::getCity, k));
        }

        return airportMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
    }

    /**
     * Create a new airport. Code is uppercased and checked for uniqueness.
     */
    @Transactional
    @CacheEvict(value = "airportList", allEntries = true)
    public Airport createAirport(String code, String name, String city) {
        if (code == null || code.isBlank()) {
            throw new BadRequestException("机场代码不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new BadRequestException("机场名称不能为空");
        }

        String upperCode = code.trim().toUpperCase(Locale.ROOT);
        Long count = airportMapper.selectCount(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, upperCode));
        if (count > 0) {
            throw new BadRequestException("机场代码 " + upperCode + " 已存在");
        }

        Airport airport = new Airport();
        airport.setCode(upperCode);
        airport.setName(name.trim());
        airport.setCity(city != null ? city.trim() : "");
        airport.setCreatedAt(LocalDateTime.now());
        airportMapper.insert(airport);

        log.info("Airport created: code={}, name={}, city={}", upperCode, name, city);
        return airport;
    }

    /**
     * Update an existing airport. Code is uppercased and uniqueness is checked
     * (excluding the current airport).
     */
    @Transactional
    @CacheEvict(value = "airportList", allEntries = true)
    public Airport updateAirport(Long id, String code, String name, String city) {
        Airport airport = airportMapper.selectById(id);
        if (airport == null) {
            throw new ResourceNotFoundException("机场");
        }

        if (code != null && !code.isBlank()) {
            String upperCode = code.trim().toUpperCase(Locale.ROOT);
            if (!upperCode.equals(airport.getCode())) {
                Long count = airportMapper.selectCount(
                        new LambdaQueryWrapper<Airport>()
                                .eq(Airport::getCode, upperCode)
                                .ne(Airport::getId, id));
                if (count > 0) {
                    throw new BadRequestException("机场代码 " + upperCode + " 已存在");
                }
                airport.setCode(upperCode);
            }
        }

        if (name != null && !name.isBlank()) {
            airport.setName(name.trim());
        }
        if (city != null) {
            airport.setCity(city.trim());
        }

        airportMapper.updateById(airport);
        log.info("Airport updated: id={}, code={}, name={}", id, airport.getCode(), airport.getName());
        return airport;
    }

    /**
     * Delete an airport. Checks for related flights first to prevent
     * deleting airports that are still referenced.
     *
     * @return the number of related flights (0 = safe to delete)
     */
    public int countRelatedFlights(Long airportId) {
        Long count = flightMapper.selectCount(
                new LambdaQueryWrapper<Flight>()
                        .eq(Flight::getDepartureAirportId, airportId)
                        .or()
                        .eq(Flight::getArrivalAirportId, airportId));
        return count != null ? count.intValue() : 0;
    }

    /**
     * Delete an airport after verifying no flights reference it.
     *
     * @throws BadRequestException if flights still reference this airport
     */
    @Transactional
    @CacheEvict(value = "airportList", allEntries = true)
    public void deleteAirport(Long id) {
        Airport airport = airportMapper.selectById(id);
        if (airport == null) {
            throw new ResourceNotFoundException("机场");
        }

        int relatedFlights = countRelatedFlights(id);
        if (relatedFlights > 0) {
            throw new BadRequestException(
                    "无法删除机场 " + airport.getCode() + "：仍有 " + relatedFlights + " 个航班关联此机场，请先删除或迁移相关航班");
        }

        airportMapper.deleteById(id);
        log.info("Airport deleted: id={}, code={}, name={}", id, airport.getCode(), airport.getName());
    }
}