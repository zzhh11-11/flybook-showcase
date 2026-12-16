-- V25: Composite indexes for popular-route / popular-destination aggregations
-- and auto-transit hub discovery.
--
-- These indexes support the WHERE departure_time > NOW() filter plus the
-- GROUP BY columns used by FlightMapper.selectPopularRoutes/selectPopularDestinations
-- and the count(*) hub query in FlightService.searchAutoTransit.

CREATE INDEX idx_flights_dep_time_dep_airport ON flights(departure_time, departure_airport_id);
CREATE INDEX idx_flights_dep_time_arr_airport ON flights(departure_time, arrival_airport_id);
