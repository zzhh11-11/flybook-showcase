package com.flight.service;

import com.flight.dto.request.SearchRequest;
import com.flight.dto.response.FlightVO;
import com.flight.dto.response.ItineraryVO;
import com.flight.entity.*;
import com.flight.mapper.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("FlightService Unit Tests")
class FlightServiceTest {

    @Mock
    private FlightMapper flightMapper;

    @Mock
    private AirlineMapper airlineMapper;

    @Mock
    private AirportMapper airportMapper;

    @Mock
    private CabinClassMapper cabinClassMapper;

    @Mock
    private SeatMapper seatMapper;

    @Mock
    private FlightSeatSummaryMapper flightSeatSummaryMapper;

    @Mock
    private LocalFlightService localFlightService;

    @Mock
    private FlightDataService flightDataService;

    @Mock
    private FlightFilterService flightFilterService;

    @Mock
    private CacheService cacheService;

    @Mock
    private PricingService pricingService;

    @Mock
    private AirportCacheService airportCacheService;

    @Mock
    private FlightRouteCacheService flightRouteCacheService;

    @InjectMocks
    private FlightService flightService;

    @Test
    void tomorrowDealsReturnLowestAvailableFareOncePerRoute() {
        Airport from = new Airport();
        from.setId(1L);
        Airport to = new Airport();
        to.setId(2L);
        given(airportCacheService.getByCode("PEK")).willReturn(from);
        given(airportCacheService.getByCode("SHA")).willReturn(to);
        given(flightMapper.selectList(any())).willReturn(List.of(new Flight()));
        FlightService spy = org.mockito.Mockito.spy(flightService);
        FlightVO sold = deal(100, 0);
        FlightVO unavailable = deal(0, 3);
        FlightVO best = deal(500, 1);
        org.mockito.Mockito.doReturn(List.of(sold, unavailable, deal(800, 10), best))
                .when(spy).toFlightVOList(any());
        assertThat(spy.getTomorrowDeals(List.of("PEK-SHA", "PEK-SHA", "XXX-PEK"))).containsExactly(best);
        then(flightMapper).should().selectList(any());
    }

    private FlightVO deal(int price, int seats) {
        FlightVO flight = new FlightVO();
        flight.setDepartureAirportCode("PEK");
        flight.setArrivalAirportCode("SHA");
        flight.setEconomyPrice(BigDecimal.valueOf(price));
        flight.setEconomySeats(seats);
        return flight;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private Flight createFlight(Long id, String flightNo, Long airlineId,
                                Long depAirportId, Long arrAirportId,
                                LocalDateTime depTime, LocalDateTime arrTime) {
        Flight flight = new Flight();
        flight.setId(id);
        flight.setFlightNo(flightNo);
        flight.setAirlineId(airlineId);
        flight.setDepartureAirportId(depAirportId);
        flight.setArrivalAirportId(arrAirportId);
        flight.setDepartureTime(depTime);
        flight.setArrivalTime(arrTime);
        flight.setDurationMinutes(150);
        flight.setStatus("NORMAL");
        flight.setPunctualityRate(new BigDecimal("95.00"));
        flight.setIsDirect(true);
        flight.setLuggageAllowance(20);
        flight.setAircraftType("Boeing 737-800");
        return flight;
    }

    private void stubToFlightVODependencies(Flight flight) {
        Airline airline = new Airline();
        airline.setId(flight.getAirlineId());
        airline.setCode("MU");
        airline.setName("China Eastern");

        Airport depAirport = new Airport();
        depAirport.setId(flight.getDepartureAirportId());
        depAirport.setCode("PEK");
        depAirport.setName("Beijing Capital");
        depAirport.setCity("Beijing");

        Airport arrAirport = new Airport();
        arrAirport.setId(flight.getArrivalAirportId());
        arrAirport.setCode("SHA");
        arrAirport.setName("Shanghai Hongqiao");
        arrAirport.setCity("Shanghai");

        FlightSeatSummary summary = new FlightSeatSummary();
        summary.setFlightId(flight.getId());
        summary.setCabinClassId(100L);
        summary.setTotalSeats(180);
        summary.setAvailableSeats(178);
        summary.setLockedSeats(0);
        summary.setSoldSeats(2);
        summary.setMinPrice(new BigDecimal("500.00"));

        CabinClass cabin = new CabinClass();
        cabin.setId(100L);
        cabin.setFlightId(flight.getId());
        cabin.setName("Economy");
        cabin.setPriceMultiplier(new BigDecimal("1.0"));

        Map<Long, Airport> airportMap = new HashMap<>();
        airportMap.put(depAirport.getId(), depAirport);
        airportMap.put(arrAirport.getId(), arrAirport);

        given(airlineMapper.selectBatchIds(anyCollection())).willReturn(List.of(airline));
        given(airportCacheService.getByIds(anyCollection())).willReturn(airportMap);
        given(flightSeatSummaryMapper.selectByFlightIds(anyCollection())).willReturn(List.of(summary));
        given(cabinClassMapper.selectList(any())).willReturn(List.of(cabin));
    }

    private void stubFilterSortPassthrough() {
        given(flightFilterService.filter(any(), any()))
                .willAnswer(invocation -> invocation.getArgument(0));
        given(flightFilterService.sort(any(), any(), any()))
                .willAnswer(invocation -> invocation.getArgument(0));
    }

    // ------------------------------------------------------------------
    // searchFlights tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should search flights by flight number")
    void searchFlights_byFlightNo() {
        // Given
        SearchRequest request = new SearchRequest();
        request.setFlightNo("MU1234");

        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(3));

        given(flightMapper.selectOne(any())).willReturn(flight);
        stubToFlightVODependencies(flight);
        stubFilterSortPassthrough();

        // When
        List<FlightVO> result = flightService.searchFlights(request, null, null);

        // Then
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getFlightNo()).isEqualTo("MU1234");
        assertThat(result.get(0).getAirlineCode()).isEqualTo("MU");
        assertThat(result.get(0).getDepartureAirportCode()).isEqualTo("PEK");
        assertThat(result.get(0).getArrivalAirportCode()).isEqualTo("SHA");
    }

    @Test
    @DisplayName("Should search flights by route and date")
    void searchFlights_byRoute() {
        // Given
        SearchRequest request = new SearchRequest();
        request.setFrom("PEK");
        request.setTo("SHA");
        request.setDate("2026-06-01");

        Airport depAirport = new Airport();
        depAirport.setId(100L);
        depAirport.setCode("PEK");

        Airport arrAirport = new Airport();
        arrAirport.setId(200L);
        arrAirport.setCode("SHA");

        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L,
                LocalDateTime.now().plusDays(7),
                LocalDateTime.now().plusDays(7).plusHours(3));

        given(airportCacheService.getByCode("PEK")).willReturn(depAirport);
        given(airportCacheService.getByCode("SHA")).willReturn(arrAirport);
        given(flightMapper.selectList(any())).willReturn(List.of(flight));
        // L2 航线缓存未命中（Mockito 对 List 默认返回空列表，需显式返回 null）
        given(flightRouteCacheService.get(any(), any(), any())).willReturn(null);
        stubToFlightVODependencies(flight);
        stubFilterSortPassthrough();

        // When
        List<FlightVO> result = flightService.searchFlights(request, null, null);

        // Then
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getFlightNo()).isEqualTo("MU1234");
    }

    @Test
    @DisplayName("An early empty route lookup must not hide newly generated flights")
    void searchDuringPreload() {
        SearchRequest request = new SearchRequest();
        request.setFrom("PEK");
        request.setTo("SHA");
        LocalDateTime departure = LocalDateTime.now().plusDays(1);
        request.setDate(departure.toLocalDate().toString());
        Airport from = new Airport();
        from.setId(100L);
        Airport to = new Airport();
        to.setId(200L);
        given(airportCacheService.getByCode("PEK")).willReturn(from);
        given(airportCacheService.getByCode("SHA")).willReturn(to);
        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L, departure, departure.plusHours(2));
        given(flightMapper.selectList(any())).willReturn(Collections.emptyList()).willReturn(List.of(flight));
        given(cacheService.get(any(), any(), org.mockito.ArgumentMatchers.eq(List.class)))
                .willReturn(Collections.emptyList());
        given(flightRouteCacheService.get(any(), any(), any())).willReturn(Collections.emptyList());
        stubToFlightVODependencies(flight);
        stubFilterSortPassthrough();

        assertThat(flightService.searchFlights(request, null, null)).isEmpty();
        then(cacheService).should(never()).put(any(), any(), any());
        then(flightRouteCacheService).should(never()).put(any(), any(), any(), any());
        assertThat(flightService.searchFlights(request, null, null))
                .extracting(FlightVO::getFlightNo).containsExactly("MU1234");
    }

    @Test
    @DisplayName("Should return empty list when no flights match")
    void searchFlights_noResults() {
        // Given
        SearchRequest request = new SearchRequest();
        request.setFlightNo("NONEXISTENT");

        given(flightMapper.selectOne(any())).willReturn(null);
        stubFilterSortPassthrough();

        // When
        List<FlightVO> result = flightService.searchFlights(request, null, null);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("Should return empty list when route airports are not found")
    void searchFlights_airportNotFound() {
        // Given
        SearchRequest request = new SearchRequest();
        request.setFrom("XYZ");
        request.setTo("ABC");
        request.setDate("2026-06-01");

        given(airportCacheService.getByCode(any())).willReturn(null);

        // When
        List<FlightVO> result = flightService.searchFlights(request, null, null);

        // Then
        assertThat(result).isEmpty();
    }

    // ------------------------------------------------------------------
    // getFlightById tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should return FlightVO when flight is found by ID")
    void getFlightById_found() {
        // Given
        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(3));

        given(flightMapper.selectById(1L)).willReturn(flight);
        stubToFlightVODependencies(flight);

        // When
        FlightVO result = flightService.getFlightById(1L);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getFlightNo()).isEqualTo("MU1234");
    }

    @Test
    @DisplayName("Should return null when flight is not found by ID")
    void getFlightById_notFound() {
        // Given
        given(flightMapper.selectById(999L)).willReturn(null);

        // When
        FlightVO result = flightService.getFlightById(999L);

        // Then
        assertThat(result).isNull();
    }

    // ------------------------------------------------------------------
    // toFlightVO full conversion test
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should convert Flight entity to FlightVO with all fields populated")
    void toFlightVO_full() {
        // Given
        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L,
                LocalDateTime.of(2026, 6, 1, 8, 0),
                LocalDateTime.of(2026, 6, 1, 11, 0));

        Airline airline = new Airline();
        airline.setId(1L);
        airline.setCode("MU");
        airline.setName("China Eastern");

        Airport depAirport = new Airport();
        depAirport.setId(100L);
        depAirport.setCode("PEK");
        depAirport.setName("Beijing Capital");
        depAirport.setCity("Beijing");

        Airport arrAirport = new Airport();
        arrAirport.setId(200L);
        arrAirport.setCode("SHA");
        arrAirport.setName("Shanghai Hongqiao");
        arrAirport.setCity("Shanghai");

        // Economy cabin with seats
        CabinClass economyCabin = new CabinClass();
        economyCabin.setId(10L);
        economyCabin.setFlightId(1L);
        economyCabin.setName("Economy");
        economyCabin.setPriceMultiplier(new BigDecimal("1.0"));

        Seat economySeat = new Seat();
        economySeat.setId(100L);
        economySeat.setFlightId(1L);
        economySeat.setCabinClassId(10L);
        economySeat.setSeatNo("1A");
        economySeat.setStatus(Seat.STATUS_AVAILABLE);
        economySeat.setPrice(new BigDecimal("500.00"));

        // Business cabin with seats
        CabinClass businessCabin = new CabinClass();
        businessCabin.setId(20L);
        businessCabin.setFlightId(1L);
        businessCabin.setName("Business");
        businessCabin.setPriceMultiplier(new BigDecimal("2.0"));

        Seat businessSeat = new Seat();
        businessSeat.setId(200L);
        businessSeat.setFlightId(1L);
        businessSeat.setCabinClassId(20L);
        businessSeat.setSeatNo("31A");
        businessSeat.setStatus(Seat.STATUS_AVAILABLE);
        businessSeat.setPrice(new BigDecimal("1250.00"));

        // First cabin with seats
        CabinClass firstCabin = new CabinClass();
        firstCabin.setId(30L);
        firstCabin.setFlightId(1L);
        firstCabin.setName("First");
        firstCabin.setPriceMultiplier(new BigDecimal("4.0"));

        Seat firstSeat = new Seat();
        firstSeat.setId(300L);
        firstSeat.setFlightId(1L);
        firstSeat.setCabinClassId(30L);
        firstSeat.setSeatNo("36A");
        firstSeat.setStatus(Seat.STATUS_AVAILABLE);
        firstSeat.setPrice(new BigDecimal("2000.00"));

        // FlightSeatSummary for pre-aggregated seat data
        FlightSeatSummary economySummary = new FlightSeatSummary();
        economySummary.setFlightId(1L);
        economySummary.setCabinClassId(10L);
        economySummary.setTotalSeats(1);
        economySummary.setAvailableSeats(1);
        economySummary.setMinPrice(new BigDecimal("500.00"));

        FlightSeatSummary businessSummary = new FlightSeatSummary();
        businessSummary.setFlightId(1L);
        businessSummary.setCabinClassId(20L);
        businessSummary.setTotalSeats(1);
        businessSummary.setAvailableSeats(1);
        businessSummary.setMinPrice(new BigDecimal("1250.00"));

        FlightSeatSummary firstSummary = new FlightSeatSummary();
        firstSummary.setFlightId(1L);
        firstSummary.setCabinClassId(30L);
        firstSummary.setTotalSeats(1);
        firstSummary.setAvailableSeats(1);
        firstSummary.setMinPrice(new BigDecimal("2000.00"));

        Map<Long, Airport> airportMap = new HashMap<>();
        airportMap.put(depAirport.getId(), depAirport);
        airportMap.put(arrAirport.getId(), arrAirport);

        given(airlineMapper.selectBatchIds(anyCollection())).willReturn(List.of(airline));
        given(airportCacheService.getByIds(anyCollection())).willReturn(airportMap);
        given(flightSeatSummaryMapper.selectByFlightIds(anyCollection()))
                .willReturn(List.of(economySummary, businessSummary, firstSummary));
        given(cabinClassMapper.selectList(any())).willReturn(List.of(economyCabin, businessCabin, firstCabin));

        // When
        FlightVO vo = flightService.toFlightVO(flight);

        // Then - basic fields
        assertThat(vo.getId()).isEqualTo(1L);
        assertThat(vo.getFlightNo()).isEqualTo("MU1234");
        assertThat(vo.getDepartureTime()).isEqualTo(LocalDateTime.of(2026, 6, 1, 8, 0));
        assertThat(vo.getArrivalTime()).isEqualTo(LocalDateTime.of(2026, 6, 1, 11, 0));
        assertThat(vo.getDurationMinutes()).isEqualTo(150);
        assertThat(vo.getStatus()).isEqualTo("NORMAL");
        assertThat(vo.getIsDirect()).isTrue();
        assertThat(vo.getLuggageAllowance()).isEqualTo(20);
        assertThat(vo.getAircraftType()).isEqualTo("Boeing 737-800");

        // Then - airline fields
        assertThat(vo.getAirlineCode()).isEqualTo("MU");
        assertThat(vo.getAirlineName()).isEqualTo("China Eastern");

        // Then - airport fields
        assertThat(vo.getDepartureAirportCode()).isEqualTo("PEK");
        assertThat(vo.getDepartureAirportName()).isEqualTo("Beijing Capital");
        assertThat(vo.getDepartureCity()).isEqualTo("Beijing");
        assertThat(vo.getArrivalAirportCode()).isEqualTo("SHA");
        assertThat(vo.getArrivalAirportName()).isEqualTo("Shanghai Hongqiao");
        assertThat(vo.getArrivalCity()).isEqualTo("Shanghai");

        // Then - cabin prices and seat counts
        assertThat(vo.getEconomyPrice()).isEqualByComparingTo(new BigDecimal("500.00"));
        assertThat(vo.getEconomySeats()).isEqualTo(1);
        assertThat(vo.getBusinessPrice()).isEqualByComparingTo(new BigDecimal("1250.00"));
        assertThat(vo.getBusinessSeats()).isEqualTo(1);
        assertThat(vo.getFirstPrice()).isEqualByComparingTo(new BigDecimal("2000.00"));
        assertThat(vo.getFirstSeats()).isEqualTo(1);
    }

    @Test
    @DisplayName("Should handle null airline and airport gracefully in toFlightVO")
    void toFlightVO_nullRefs() {
        // Given
        Flight flight = createFlight(1L, "MU1234", 1L, 100L, 200L,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(3));

        given(airlineMapper.selectBatchIds(anyCollection())).willReturn(Collections.emptyList());
        given(airportCacheService.getByIds(anyCollection())).willReturn(Collections.emptyMap());
        given(flightSeatSummaryMapper.selectByFlightIds(anyCollection())).willReturn(Collections.emptyList());
        given(cabinClassMapper.selectList(any())).willReturn(Collections.emptyList());

        // When
        FlightVO vo = flightService.toFlightVO(flight);

        // Then
        assertThat(vo.getId()).isEqualTo(1L);
        assertThat(vo.getFlightNo()).isEqualTo("MU1234");
        assertThat(vo.getAirlineCode()).isNull();
        assertThat(vo.getDepartureAirportCode()).isNull();
        assertThat(vo.getArrivalAirportCode()).isNull();
        assertThat(vo.getEconomyPrice()).isNull();
        assertThat(vo.getEconomySeats()).isNull();
    }

    // ------------------------------------------------------------------
    // buildItinerary (static utility) tests
    // ------------------------------------------------------------------

    private FlightVO createFlightVO(String depCity, String arrCity,
                                    LocalDateTime depTime, LocalDateTime arrTime,
                                    BigDecimal price) {
        FlightVO vo = new FlightVO();
        vo.setDepartureCity(depCity);
        vo.setArrivalCity(arrCity);
        vo.setDepartureTime(depTime);
        vo.setArrivalTime(arrTime);
        vo.setEconomyPrice(price);
        return vo;
    }

    @Test
    @DisplayName("buildItinerary should correctly assemble two flight segments")
    void buildItinerary_normalCase() {
        FlightVO first = createFlightVO("Beijing", "Shanghai",
                LocalDateTime.of(2026, 6, 24, 8, 0),
                LocalDateTime.of(2026, 6, 24, 10, 0),
                new BigDecimal("800"));
        FlightVO second = createFlightVO("Shanghai", "Guangzhou",
                LocalDateTime.of(2026, 6, 24, 12, 0),
                LocalDateTime.of(2026, 6, 24, 14, 0),
                new BigDecimal("600"));

        ItineraryVO itinerary = FlightService.buildItinerary(
                first, second, 120, "Shanghai", "SHA");

        assertThat(itinerary.getSegments()).hasSize(2);
        assertThat(itinerary.getDepartureCity()).isEqualTo("Beijing");
        assertThat(itinerary.getArrivalCity()).isEqualTo("Guangzhou");
        assertThat(itinerary.getConnectionMinutes()).isEqualTo(120);
        assertThat(itinerary.getTotalPrice()).isEqualByComparingTo(new BigDecimal("1400"));
        assertThat(itinerary.getTransitCity()).isEqualTo("Shanghai");
        assertThat(itinerary.getTransitAirport()).isEqualTo("SHA");
    }

    @Test
    @DisplayName("buildItinerary should calculate total duration correctly")
    void buildItinerary_totalDuration() {
        FlightVO first = createFlightVO("A", "B",
                LocalDateTime.of(2026, 6, 24, 8, 0),
                LocalDateTime.of(2026, 6, 24, 10, 0),
                new BigDecimal("500"));
        FlightVO second = createFlightVO("B", "C",
                LocalDateTime.of(2026, 6, 24, 12, 0),
                LocalDateTime.of(2026, 6, 24, 15, 0),
                new BigDecimal("500"));

        ItineraryVO itinerary = FlightService.buildItinerary(
                first, second, 120, "B", "B");

        // Total: 8:00 to 15:00 = 7 hours = 420 minutes
        assertThat(itinerary.getTotalDurationMinutes()).isEqualTo(420);
    }

    @Test
    @DisplayName("buildItinerary should handle cross-day arrival (clock-time wrap)")
    void buildItinerary_crossDayArrival() {
        FlightVO first = createFlightVO("A", "B",
                LocalDateTime.of(2026, 6, 24, 22, 0),
                LocalDateTime.of(2026, 6, 24, 23, 30),
                new BigDecimal("500"));
        FlightVO second = createFlightVO("B", "C",
                LocalDateTime.of(2026, 6, 25, 1, 0),
                LocalDateTime.of(2026, 6, 25, 2, 30),
                new BigDecimal("500"));

        ItineraryVO itinerary = FlightService.buildItinerary(
                first, second, 90, "B", "B");

        // Total: 22:00 to next-day 02:30 = 4.5 hours = 270 minutes
        assertThat(itinerary.getTotalDurationMinutes()).isEqualTo(270);
    }

    @Test
    @DisplayName("buildItinerary should handle null prices gracefully")
    void buildItinerary_nullPrices() {
        FlightVO first = createFlightVO("A", "B",
                LocalDateTime.of(2026, 6, 24, 8, 0),
                LocalDateTime.of(2026, 6, 24, 10, 0),
                null);
        FlightVO second = createFlightVO("B", "C",
                LocalDateTime.of(2026, 6, 24, 12, 0),
                LocalDateTime.of(2026, 6, 24, 14, 0),
                new BigDecimal("600"));

        ItineraryVO itinerary = FlightService.buildItinerary(
                first, second, 120, "B", "B");

        assertThat(itinerary.getTotalPrice()).isEqualByComparingTo(new BigDecimal("600"));
    }

    @Test
    @DisplayName("buildItinerary should handle both null prices as zero")
    void buildItinerary_bothNullPrices() {
        FlightVO first = createFlightVO("A", "B",
                LocalDateTime.of(2026, 6, 24, 8, 0),
                LocalDateTime.of(2026, 6, 24, 10, 0),
                null);
        FlightVO second = createFlightVO("B", "C",
                LocalDateTime.of(2026, 6, 24, 12, 0),
                LocalDateTime.of(2026, 6, 24, 14, 0),
                null);

        ItineraryVO itinerary = FlightService.buildItinerary(
                first, second, 120, "B", "B");

        assertThat(itinerary.getTotalPrice()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    // ------------------------------------------------------------------
    // getPopularDestinations tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should fall back to flight-count ranking when filtered popular destinations are empty")
    void getPopularDestinations_fallbackWhenFilteredEmpty() {
        // Given
        List<Map<String, Object>> fallback = List.of(
                Map.of("city", "Shanghai", "code", "SHA", "cnt", 50L),
                Map.of("city", "Beijing", "code", "PEK", "cnt", 40L),
                Map.of("city", "Guangzhou", "code", "CAN", "cnt", 30L)
        );
        given(flightMapper.selectPopularDestinations()).willReturn(Collections.emptyList());
        given(flightMapper.selectPopularDestinationsFallback()).willReturn(fallback);

        // When
        List<Map<String, Object>> result = flightService.getPopularDestinations();

        // Then
        assertThat(result).isEqualTo(fallback);
    }

    @Test
    @DisplayName("Should fall back when filtered popular destinations have fewer than 3 results")
    void getPopularDestinations_fallbackWhenFilteredLessThanThree() {
        // Given
        List<Map<String, Object>> filtered = List.of(
                Map.of("city", "Shanghai", "code", "SHA", "cnt", 5L),
                Map.of("city", "Beijing", "code", "PEK", "cnt", 3L)
        );
        List<Map<String, Object>> fallback = List.of(
                Map.of("city", "Shanghai", "code", "SHA", "cnt", 50L),
                Map.of("city", "Beijing", "code", "PEK", "cnt", 40L),
                Map.of("city", "Guangzhou", "code", "CAN", "cnt", 30L),
                Map.of("city", "Shenzhen", "code", "SZX", "cnt", 20L)
        );
        given(flightMapper.selectPopularDestinations()).willReturn(filtered);
        given(flightMapper.selectPopularDestinationsFallback()).willReturn(fallback);

        // When
        List<Map<String, Object>> result = flightService.getPopularDestinations();

        // Then
        assertThat(result).isEqualTo(fallback);
    }

    @Test
    @DisplayName("Should return filtered popular destinations when at least 3 results exist")
    void getPopularDestinations_filteredResultsSufficient() {
        // Given
        List<Map<String, Object>> filtered = List.of(
                Map.of("city", "Shanghai", "code", "SHA", "cnt", 20L),
                Map.of("city", "Beijing", "code", "PEK", "cnt", 15L),
                Map.of("city", "Guangzhou", "code", "CAN", "cnt", 10L)
        );
        given(flightMapper.selectPopularDestinations()).willReturn(filtered);

        // When
        List<Map<String, Object>> result = flightService.getPopularDestinations();

        // Then
        assertThat(result).isEqualTo(filtered);
        then(flightMapper).should(never()).selectPopularDestinationsFallback();
    }

}
