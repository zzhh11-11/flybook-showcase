package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.entity.Passenger;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.PassengerMapper;
import com.flight.util.IdCardValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static com.flight.util.SecurityUtil.getCurrentUserId;

/**
 * Service for managing frequently-used passenger information.
 * Each authenticated user can save up to {@value #MAX_PASSENGERS_PER_USER} passengers.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class PassengerService {

    private static final int MAX_PASSENGERS_PER_USER = 10;

    /** 乘客姓名最大长度（字符）。 */
    private static final int MAX_NAME_LENGTH = 50;

    /** 最小的可打印 ASCII 字符（0x20，空格）；小于它的都是控制字符。 */
    private static final char MIN_PRINTABLE_CHAR = 0x20;

    private final PassengerMapper passengerMapper;

    /**
     * Get all frequently-used passengers for the current user.
     */
    public List<Passenger> getMyPassengers() {
        Long userId = getCurrentUserId();
        List<Passenger> passengers = passengerMapper.selectList(
                new LambdaQueryWrapper<Passenger>()
                        .eq(Passenger::getUserId, userId)
                        .orderByDesc(Passenger::getIsDefault)
                        .orderByAsc(Passenger::getId));
        // Populate the transient linkedAdultName for display on the passenger card.
        for (Passenger p : passengers) {
            if (p.getLinkedAdultId() != null && !"ADULT".equals(p.getTicketType())) {
                Passenger adult = passengerMapper.selectById(p.getLinkedAdultId());
                if (adult != null) {
                    p.setLinkedAdultName(adult.getName());
                }
            }
        }
        return passengers;
    }

    /**
     * Add a new frequently-used passenger for the current user.
     * Validates required fields and enforces the per-user limit.
     */
    public Passenger addPassenger(Passenger passenger) {
        Long userId = getCurrentUserId();
        passenger.setUserId(userId);

        // Validate mandatory fields
        if (passenger.getName() == null || passenger.getName().isBlank()) {
            throw new BadRequestException("姓名不能为空");
        }
        validatePassengerName(passenger.getName());
        if (passenger.getIdCard() == null || passenger.getIdCard().isBlank()) {
            throw new BadRequestException("身份证号不能为空");
        }

        // Enforce per-user limit
        Long count = passengerMapper.selectCount(
                new LambdaQueryWrapper<Passenger>()
                        .eq(Passenger::getUserId, userId));
        if (count >= MAX_PASSENGERS_PER_USER) {
            throw new BadRequestException("常用乘客最多可保存" + MAX_PASSENGERS_PER_USER + "位");
        }

        // Set defaults
        if (passenger.getTicketType() == null || passenger.getTicketType().isBlank()) {
            passenger.setTicketType("ADULT");
        }
        if (passenger.getIsDefault() == null) {
            passenger.setIsDefault(false);
        }

        // Defensive validation: idCard format must match ticketType
        if (!IdCardValidator.validate(passenger.getIdCard(), passenger.getTicketType())) {
            throw new BadRequestException(IdCardValidator.getErrorMessage(passenger.getTicketType()));
        }

        // Child/infant passengers must be linked to an adult passenger
        validateChildInfantLinkage(passenger.getTicketType(), passenger.getLinkedAdultId());
        passenger.setCreatedAt(LocalDateTime.now());
        passenger.setUpdatedAt(LocalDateTime.now());

        // If new passenger is marked as default, clear previous default first
        if (Boolean.TRUE.equals(passenger.getIsDefault())) {
            clearDefaultForUser(userId);
        }

        passengerMapper.insert(passenger);
        log.info("User {} added passenger {} (name={})", userId, passenger.getId(), passenger.getName());
        return passenger;
    }

    /** 校验乘客姓名：长度 ≤ 50 且不含 HTML/控制字符（防止脏数据与潜在的存储型 XSS 载荷）。 */
    private static void validatePassengerName(String name) {
        if (name.length() > MAX_NAME_LENGTH) {
            throw new BadRequestException("姓名长度不能超过" + MAX_NAME_LENGTH);
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '<' || c == '>' || c < MIN_PRINTABLE_CHAR) {
                throw new BadRequestException("姓名包含非法字符");
            }
        }
    }

    /**
     * Update an existing passenger. Only the owning user may update.
     * Non-null fields from the input are applied; null fields are left unchanged.
     */
    public void updatePassenger(Long id, Passenger input) {
        Long userId = getCurrentUserId();
        Passenger existing = passengerMapper.selectById(id);
        if (existing == null) {
            throw new ResourceNotFoundException("常用乘客");
        }
        if (!existing.getUserId().equals(userId)) {
            throw new BadRequestException("无权操作该乘客信息");
        }

        if (input.getName() != null && !input.getName().isBlank()) {
            validatePassengerName(input.getName());
            existing.setName(input.getName());
        }
        if (input.getIdCard() != null && !input.getIdCard().isBlank()) {
            existing.setIdCard(input.getIdCard());
        }
        if (input.getPhone() != null) {
            existing.setPhone(input.getPhone());
        }
        if (input.getTicketType() != null && !input.getTicketType().isBlank()) {
            existing.setTicketType(input.getTicketType());
        }
        if (input.getLinkedAdultId() != null) {
            existing.setLinkedAdultId(input.getLinkedAdultId());
        }
        if (input.getIsDefault() != null) {
            // If marking as default, clear previous default first
            if (Boolean.TRUE.equals(input.getIsDefault()) && !Boolean.TRUE.equals(existing.getIsDefault())) {
                clearDefaultForUser(userId);
            }
            existing.setIsDefault(input.getIsDefault());
        }
        if (input.getEmail() != null) {
            existing.setEmail(input.getEmail());
        }
        if (input.getBirthDate() != null) {
            existing.setBirthDate(input.getBirthDate());
        }
        if (input.getGender() != null) {
            existing.setGender(input.getGender());
        }
        if (input.getNationality() != null) {
            existing.setNationality(input.getNationality());
        }
        if (input.getPassportNo() != null) {
            existing.setPassportNo(input.getPassportNo());
        }
        if (input.getPassportExpiry() != null) {
            existing.setPassportExpiry(input.getPassportExpiry());
        }

        // Normalize child/infant linkage:
        // adults must not carry a linked adult; children/infants must link a valid adult.
        if ("ADULT".equals(existing.getTicketType())) {
            existing.setLinkedAdultId(null);
        } else {
            validateChildInfantLinkage(existing.getTicketType(), existing.getLinkedAdultId());
        }

        // Defensive validation: idCard format must match ticketType on the merged entity
        if (!IdCardValidator.validate(existing.getIdCard(), existing.getTicketType())) {
            throw new BadRequestException(IdCardValidator.getErrorMessage(existing.getTicketType()));
        }

        existing.setUpdatedAt(LocalDateTime.now());

        passengerMapper.updateById(existing);
        log.info("User {} updated passenger {}", userId, id);
    }

    /**
     * Delete a passenger. Only the owning user may delete.
     */
    public void deletePassenger(Long id) {
        Long userId = getCurrentUserId();
        Passenger existing = passengerMapper.selectById(id);
        if (existing == null) {
            throw new ResourceNotFoundException("常用乘客");
        }
        if (!existing.getUserId().equals(userId)) {
            throw new BadRequestException("无权操作该乘客信息");
        }
        passengerMapper.deleteById(id);
        log.info("User {} deleted passenger {}", userId, id);
    }

    /**
     * Mark a passenger as the user's default. Clears any previous default first,
     * so each user has at most one default passenger.
     */
    @Transactional
    public void setDefault(Long id) {
        Long userId = getCurrentUserId();
        Passenger existing = passengerMapper.selectById(id);
        if (existing == null) {
            throw new ResourceNotFoundException("常用乘客");
        }
        if (!existing.getUserId().equals(userId)) {
            throw new BadRequestException("无权操作该乘客信息");
        }
        clearDefaultForUser(userId);
        existing.setIsDefault(true);
        existing.setUpdatedAt(LocalDateTime.now());
        passengerMapper.updateById(existing);
        log.info("User {} set passenger {} as default", userId, id);
    }

    /**
     * Internal helper: clear the default flag for all passengers of a user.
     */
    private void clearDefaultForUser(Long userId) {
        passengerMapper.update(null,
                new LambdaUpdateWrapper<Passenger>()
                        .eq(Passenger::getUserId, userId)
                        .eq(Passenger::getIsDefault, true)
                        .set(Passenger::getIsDefault, false));
    }

    /**
     * Validate the "儿童/婴儿票自动关联成人" rule:
     * a CHILD or INFANT passenger must be linked to an existing ADULT passenger
     * that belongs to the same user.
     */
    private void validateChildInfantLinkage(String ticketType, Long linkedAdultId) {
        if (!"CHILD".equals(ticketType) && !"INFANT".equals(ticketType)) {
            return;
        }
        if (linkedAdultId == null) {
            throw new BadRequestException("儿童/婴儿乘客必须关联一位成人乘客");
        }
        Passenger adult = passengerMapper.selectById(linkedAdultId);
        if (adult == null || !"ADULT".equals(adult.getTicketType())) {
            throw new BadRequestException("关联的成人乘客不存在或不是成人类型");
        }
        if (!adult.getUserId().equals(getCurrentUserId())) {
            throw new BadRequestException("只能关联本人名下的成人乘客");
        }
    }
}