package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.entity.Passenger;
import com.flight.service.PassengerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * REST controller for managing frequently-used passengers.
 * All endpoints require authentication.
 */
@Slf4j
@RestController
@RequestMapping("/api/user/passengers")
@RequiredArgsConstructor
@Tag(name = "常用乘客", description = "常用乘客信息 CRUD 与默认设置")
public class PassengerController {

    private final PassengerService passengerService;

    /**
     * List all frequently-used passengers for the current user.
     */
    @GetMapping
    public Result<List<Passenger>> getMyPassengers() {
        List<Passenger> passengers = passengerService.getMyPassengers();
        return Result.ok(passengers);
    }

    /**
     * Add a new frequently-used passenger.
     */
    @PostMapping
    public Result<Passenger> addPassenger(@Valid @RequestBody Passenger passenger) {
        Passenger created = passengerService.addPassenger(passenger);
        return Result.ok(created);
    }

    /**
     * Update an existing passenger. Only the owning user can update.
     */
    @PutMapping("/{id}")
    public Result<Void> updatePassenger(@PathVariable Long id,
                                        @Valid @RequestBody Passenger passenger) {
        passengerService.updatePassenger(id, passenger);
        return Result.ok(null);
    }

    /**
     * Delete a passenger. Only the owning user can delete.
     */
    @DeleteMapping("/{id}")
    public Result<Void> deletePassenger(@PathVariable Long id) {
        passengerService.deletePassenger(id);
        return Result.ok(null);
    }

    /**
     * Mark a passenger as the user's default for booking.
     * Clears any previous default first; only one default per user is allowed.
     */
    @Operation(summary = "设置默认乘客")
    @PutMapping("/{id}/default")
    public Result<Void> setDefault(@PathVariable Long id) {
        passengerService.setDefault(id);
        return Result.ok(null);
    }
}