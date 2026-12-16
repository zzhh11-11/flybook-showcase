package com.flight.es;

import org.springframework.data.domain.Pageable;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * ES 航班检索仓库。
 *
 * <p>{@code departureTime} / {@code arrivalTime} 在索引中以 epoch 毫秒（long）存储，
 * 因此所有范围查询参数统一使用 {@code Long}（毫秒时间戳），避免 Spring Data ES
 * 对 {@code LocalDateTime} 做日期转换时失败。</p>
 */
@Repository
public interface FlightSearchRepository extends ElasticsearchRepository<FlightDocument, Long> {

    // --- City-based queries (legacy, kept for backward compatibility) ---

    List<FlightDocument> findByDepartureCityAndArrivalCityAndDepartureTimeBetween(
            String departureCity, String arrivalCity,
            Long start, Long end);

    List<FlightDocument> findByFlightNoContaining(String flightNo);

    List<FlightDocument> findByDepartureCityAndDepartureTimeBetween(
            String departureCity, Long start, Long end);

    List<FlightDocument> findByArrivalCityAndDepartureTimeBetween(
            String arrivalCity, Long start, Long end);

    List<FlightDocument> findByDepartureCity(String departureCity);

    List<FlightDocument> findByArrivalCity(String arrivalCity);

    // --- Airport-code-based queries (preferred — SearchRequest uses IATA codes) ---

    List<FlightDocument> findByDepartureAirportCodeAndArrivalAirportCodeAndDepartureTimeBetween(
            String departureAirportCode, String arrivalAirportCode,
            Long start, Long end, Pageable pageable);

    List<FlightDocument> findByDepartureAirportCodeAndDepartureTimeBetween(
            String departureAirportCode, Long start, Long end, Pageable pageable);

    List<FlightDocument> findByArrivalAirportCodeAndDepartureTimeBetween(
            String arrivalAirportCode, Long start, Long end, Pageable pageable);

    List<FlightDocument> findByFlightNoContainingAndDepartureTimeBetween(
            String flightNo, Long start, Long end, Pageable pageable);

    List<FlightDocument> findByDepartureAirportCode(String departureAirportCode);

    List<FlightDocument> findByArrivalAirportCode(String arrivalAirportCode);
}
