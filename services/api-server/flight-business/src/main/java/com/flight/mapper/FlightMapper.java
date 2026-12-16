package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.Flight;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface FlightMapper extends BaseMapper<Flight> {

    /**
     * Query popular routes from future flights grouped by departure/arrival airport codes.
     * Used as fallback when search_history has insufficient data.
     *
     * @param limit maximum number of route records to return
     * @return list of maps containing fromCode, toCode, cnt
     */
    @Select("SELECT dep.code AS fromCode, dep.city AS fromCity, "
            + "arr.code AS toCode, arr.city AS toCity, COUNT(*) AS cnt "
            + "FROM flights f "
            + "JOIN airports dep ON f.departure_airport_id = dep.id "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "WHERE f.departure_time > NOW() "
            + "  AND f.is_archived = FALSE "
            + "  AND EXISTS ("
            + "    SELECT 1 FROM flight_seat_summary fss "
            + "    WHERE fss.flight_id = f.id AND fss.available_seats > 0"
            + "  ) "
            + "GROUP BY dep.code, arr.code "
            + "ORDER BY cnt DESC "
            + "LIMIT #{limit}")
    List<Map<String, Object>> selectPopularRoutes(@Param("limit") int limit);

    /**
     * Query top destination cities from future flights.
     *
     * @return list of maps containing city, code, cnt
     */
    @Select("SELECT arr.city, arr.code, COUNT(*) AS cnt "
            + "FROM flights f "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "WHERE f.departure_time > NOW() "
            + "  AND f.is_archived = FALSE "
            + "  AND EXISTS ("
            + "    SELECT 1 FROM flight_seat_summary ss "
            + "    WHERE ss.flight_id = f.id AND ss.available_seats > 0"
            + "  ) "
            + "GROUP BY arr.city, arr.code "
            + "ORDER BY cnt DESC "
            + "LIMIT 10")
    List<Map<String, Object>> selectPopularDestinations();

    /**
     * Fallback query for popular destinations when the seat-filtered query
     * returns no or too few results. Uses flight count only without requiring
     * available seats, preserving the original ranking behavior.
     *
     * @return list of maps containing city, code, cnt
     */
    @Select("SELECT arr.city, arr.code, COUNT(*) AS cnt "
            + "FROM flights f "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "WHERE f.departure_time > NOW() "
            + "  AND f.is_archived = FALSE "
            + "GROUP BY arr.city, arr.code "
            + "ORDER BY cnt DESC "
            + "LIMIT 10")
    List<Map<String, Object>> selectPopularDestinationsFallback();

    /**
     * Count active flights for a specific route and departure-date range.
     * Used by the sustainability preloader to avoid duplicate generation.
     */
    @Select("SELECT COUNT(*) "
            + "FROM flights "
            + "WHERE departure_airport_id = #{depAirportId} "
            + "  AND arrival_airport_id = #{arrAirportId} "
            + "  AND departure_time >= #{dayStart} "
            + "  AND departure_time < #{dayEnd} "
            + "  AND is_archived = FALSE")
    long countActiveFlightsByRouteAndDate(@Param("depAirportId") Long depAirportId,
                                          @Param("arrAirportId") Long arrAirportId,
                                          @Param("dayStart") LocalDateTime dayStart,
                                          @Param("dayEnd") LocalDateTime dayEnd);

    /**
     * Archive flights whose arrival time is before the given cutoff.
     * Soft-delete only so that foreign keys from orders remain valid.
     */
    @Update("UPDATE flights "
            + "SET is_archived = TRUE "
            + "WHERE arrival_time < #{cutoff} "
            + "  AND is_archived = FALSE")
    int archiveFlightsBefore(@Param("cutoff") LocalDateTime cutoff);

    /**
     * Count flights that are pending archive (arrival_time before cutoff and not yet archived).
     * Used by the admin flight-ops dashboard to display pending archive count.
     */
    @Select("SELECT COUNT(*) FROM flights "
            + "WHERE arrival_time < #{cutoff} AND is_archived = FALSE")
    int countPendingArchive(@Param("cutoff") LocalDateTime cutoff);

    /**
     * Archive a batch of expired flights (soft-delete). Processes at most
     * {@code batchSize} rows per call to avoid long-running locks on large
     * tables. Returns the number of rows actually archived.
     */
    @Update("UPDATE flights "
            + "SET is_archived = TRUE "
            + "WHERE id IN ("
            + "  SELECT id FROM ("
            + "    SELECT id FROM flights "
            + "    WHERE arrival_time < #{cutoff} AND is_archived = FALSE "
            + "    LIMIT #{batchSize}"
            + "  ) AS t"
            + ")")
    int archiveFlightsBeforeBatch(@Param("cutoff") LocalDateTime cutoff,
                                  @Param("batchSize") int batchSize);

    /**
     * Archive (soft-delete) a single flight by its id. Used by the admin
     * delete endpoint so that foreign keys from orders/seats remain valid.
     * Paired with {@link #unarchiveFlight} for the restore endpoint.
     *
     * @return 1 if the flight was archived, 0 otherwise
     */
    @Update("UPDATE flights SET is_archived = TRUE WHERE id = #{flightId} AND is_archived = FALSE")
    int archiveFlight(@Param("flightId") Long flightId);

    /**
     * Restore (un-archive) a single flight by its id. Allows administrators
     * to recover flights that were archived by mistake or need to be queried
     * again as active.
     *
     * @return 1 if the flight was restored, 0 otherwise
     */
    @Update("UPDATE flights SET is_archived = FALSE WHERE id = #{flightId} AND is_archived = TRUE")
    int unarchiveFlight(@Param("flightId") Long flightId);

    /**
     * Count active future flights grouped by route, used to discover
     * routes that are under-represented in the database.
     */
    @Select("SELECT dep.code AS fromCode, arr.code AS toCode, COUNT(*) AS cnt "
            + "FROM flights f "
            + "JOIN airports dep ON f.departure_airport_id = dep.id "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "WHERE f.departure_time > NOW() "
            + "  AND f.is_archived = FALSE "
            + "GROUP BY dep.code, arr.code "
            + "ORDER BY cnt DESC "
            + "LIMIT #{limit}")
    List<Map<String, Object>> selectActiveRoutes(@Param("limit") int limit);

    /**
     * Returns the distinct departure/arrival airport ID pairs for all
     * non-archived flights. Used by the coverage fill task to discover covered
     * routes without JOINing the airports table.
     */
    @Select("SELECT DISTINCT departure_airport_id, arrival_airport_id "
            + "FROM flights "
            + "WHERE is_archived = FALSE")
    List<Map<String, Object>> selectDistinctActiveRouteAirportIds();

    /**
     * Finds non-archived flights that have no records in the seats table.
     * Used by the seat consistency check to detect dirty flight data.
     * Returns flight id, flight_no, route airport codes and departure_time
     * so callers can log enough context for each problematic flight.
     *
     * @return list of maps containing id, flightNo, fromCode, toCode, departureTime
     */
    @Select("SELECT f.id, f.flight_no AS flightNo, "
            + "dep.code AS fromCode, arr.code AS toCode, "
            + "f.departure_time AS departureTime "
            + "FROM flights f "
            + "JOIN airports dep ON f.departure_airport_id = dep.id "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "WHERE f.is_archived = FALSE "
            + "  AND NOT EXISTS ("
            + "    SELECT 1 FROM seats s WHERE s.flight_id = f.id"
            + "  )")
    List<Map<String, Object>> selectFlightsWithoutSeats();

    /**
     * Select a deterministic batch of flight IDs that are archived, whose
     * arrival_time is before {@code cutoff}, and which are <b>safe to hard-delete</b>.
     *
     * <p>Flights still referenced by an order (directly via {@code orders.flight_id},
     * or indirectly via {@code orders.seat_id -> seats.id}) or by a waiting-queue
     * entry cannot be purged: {@code orders_ibfk_3} makes the seat delete fail with
     * a foreign-key violation, which previously aborted the whole cleanup run.
     * Such flights are business history and are intentionally skipped here instead
     * of having their orders deleted.</p>
     *
     * <p>Keyset pagination on {@code id > afterId} guarantees forward progress even
     * when a batch is skipped because of a transient failure, so the purge loop can
     * never spin forever on the same failing batch. {@code ORDER BY id} keeps the
     * batch deterministic, so the purge statements below and the Redis key cleanup
     * operate on exactly the same set of IDs.</p>
     *
     * @param cutoff  arrival_time upper bound (flights landed before this instant)
     * @param afterId exclusive lower bound on flight id (0 for the first batch)
     * @param batchSize maximum number of ids to return
     */
    @Select("SELECT f.id FROM flights f "
            + "WHERE f.is_archived = TRUE AND f.arrival_time < #{cutoff} AND f.id > #{afterId} "
            + "AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.flight_id = f.id) "
            + "AND NOT EXISTS (SELECT 1 FROM waiting_queue w WHERE w.flight_id = f.id) "
            + "AND NOT EXISTS (SELECT 1 FROM seats s JOIN orders o2 ON o2.seat_id = s.id "
            + "                WHERE s.flight_id = f.id) "
            + "ORDER BY f.id LIMIT #{batchSize}")
    List<Long> selectArchivedFlightIdsBeforeBatch(@Param("cutoff") LocalDateTime cutoff,
                                                  @Param("afterId") long afterId,
                                                  @Param("batchSize") int batchSize);

    // ==========================================================================
    // Hard-delete (purge) methods — used by scheduledCleanup to permanently
    // remove flights that were archived more than hardDeleteAfterDays ago.
    // Cascade: seats → flight_seat_summary → flight_inventory_segments
    //          → cabin_classes → flights.
    // Each statement deletes rows scoped to the explicit batch of flight IDs
    // selected by selectArchivedFlightIdsBeforeBatch (ORDER BY id LIMIT), so
    // all tables and the Redis key cleanup always operate on exactly
    // the same batch — the old per-statement LIMIT subqueries could pick
    // different batches and leave orphan rows behind.
    // ==========================================================================

    @Delete("<script>DELETE FROM seats WHERE flight_id IN "
            + "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int purgeSeatsByFlightIds(@Param("flightIds") List<Long> flightIds);

    /**
     * Delete the pre-aggregated seat summary rows of a batch of flights.
     *
     * <p>{@code flight_seat_summary} has no foreign key to {@code flights} but is
     * derived from the seats table, so it must be purged together with the seats
     * or it silently grows forever (~2 rows per flight, 1.9M rows before the fix).</p>
     */
    @Delete("<script>DELETE FROM flight_seat_summary WHERE flight_id IN "
            + "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int purgeSeatSummaryByFlightIds(@Param("flightIds") List<Long> flightIds);

    @Delete("<script>DELETE FROM flight_inventory_segments WHERE flight_id IN "
            + "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int purgeInventorySegmentsByFlightIds(@Param("flightIds") List<Long> flightIds);

    @Delete("<script>DELETE FROM cabin_classes WHERE flight_id IN "
            + "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int purgeCabinClassesByFlightIds(@Param("flightIds") List<Long> flightIds);

    @Delete("<script>DELETE FROM flights WHERE id IN "
            + "<foreach collection='flightIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int purgeFlightsByFlightIds(@Param("flightIds") List<Long> flightIds);

    /**
     * Returns the current maximum id of the flights table, or 0 if empty.
     * Used by {@link com.flight.service.FlightSearchSyncService} to initialize
     * the incremental sync cursor on startup (avoid rescanning historical data).
     */
    @Select("SELECT COALESCE(MAX(id), 0) FROM flights")
    long selectMaxId();

    // ==========================================================================
    // Route occupancy aggregation (admin dashboard, read-only)
    // Window: flights departed within [windowStart, windowEnd], CANCELLED
    // excluded. Occupancy = SUM(sold_seats)/SUM(total_seats) from the
    // flight_seat_summary pre-aggregated table (LOCKED seats count toward the
    // denominator but not the numerator). CANCELLED flights are excluded
    // because their seats are all released (sold≈0) and would skew occupancy.
    // COUNT(DISTINCT f.id) prevents inflation: one flight joins N cabin rows.
    // LEFT JOIN keeps dirty flights (no summary rows) in the flight count
    // with zero seats — same convention as the load-factor heatmap.
    // No departure_time index exists (dropped in V30), but flights is
    // bounded by the 10-day hard-delete purge, so a range scan is fine for
    // this low-frequency admin endpoint.
    // ==========================================================================

    /** Per-route occupancy summary over the window (no day dimension). */
    @Select("SELECT dep.code AS fromCode, arr.code AS toCode, "
            + "COUNT(DISTINCT f.id) AS flightCount, "
            + "COALESCE(SUM(ss.total_seats), 0) AS totalSeats, "
            + "COALESCE(SUM(ss.sold_seats), 0) AS soldSeats "
            + "FROM flights f "
            + "JOIN airports dep ON f.departure_airport_id = dep.id "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "LEFT JOIN flight_seat_summary ss ON ss.flight_id = f.id "
            + "WHERE f.departure_time >= #{windowStart} AND f.departure_time <= #{windowEnd} "
            + "AND f.status <> 'CANCELLED' "
            + "GROUP BY dep.code, arr.code")
    List<Map<String, Object>> selectRouteOccupancySummary(@Param("windowStart") LocalDateTime windowStart,
                                                           @Param("windowEnd") LocalDateTime windowEnd);

    /** Per-route per-day occupancy trend over the window (dep_date is a V32 stored column). */
    @Select("SELECT dep.code AS fromCode, arr.code AS toCode, f.dep_date AS depDate, "
            + "COUNT(DISTINCT f.id) AS flightCount, "
            + "COALESCE(SUM(ss.total_seats), 0) AS totalSeats, "
            + "COALESCE(SUM(ss.sold_seats), 0) AS soldSeats "
            + "FROM flights f "
            + "JOIN airports dep ON f.departure_airport_id = dep.id "
            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
            + "LEFT JOIN flight_seat_summary ss ON ss.flight_id = f.id "
            + "WHERE f.departure_time >= #{windowStart} AND f.departure_time <= #{windowEnd} "
            + "AND f.status <> 'CANCELLED' "
            + "GROUP BY dep.code, arr.code, f.dep_date")
    List<Map<String, Object>> selectRouteOccupancyDailyTrend(@Param("windowStart") LocalDateTime windowStart,
                                                             @Param("windowEnd") LocalDateTime windowEnd);
}