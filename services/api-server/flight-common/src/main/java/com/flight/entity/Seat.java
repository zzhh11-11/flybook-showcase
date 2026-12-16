package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Seat entity (compact schema after V31 migration).
 *
 * <p>Schema optimization highlights:</p>
 * <ul>
 *   <li>{@code row_no} / {@code col_no} use TINYINT UNSIGNED (1B each, was INT 4B).</li>
 *   <li>{@code is_window} / {@code is_aisle} / {@code is_emergency_exit} are merged into a
 *       single {@code attrs} TINYINT UNSIGNED bitmap (1B instead of 3B).
 *       Bit 0 = window, bit 1 = aisle, bit 2 = emergency exit.</li>
 *   <li>{@code status} uses TINYINT UNSIGNED enum (1B, was VARCHAR(20) ~10B).
 *       1 = AVAILABLE, 2 = LOCKED, 3 = SOLD.</li>
 *   <li>{@code seat_no} VARCHAR(10) is preserved for the UNIQUE constraint and API response.</li>
 * </ul>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("seats")
public class Seat {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long flightId;
    private Long cabinClassId;
    private String seatNo;
    private Integer rowNo;
    private Integer colNo;
    /** Bitmap: bit0=is_window, bit1=is_aisle, bit2=is_emergency_exit. */
    private Integer attrs;
    /** Status enum: 1=AVAILABLE, 2=LOCKED, 3=SOLD. */
    private Integer status;
    private BigDecimal price;
    @Version
    private Integer version;
    private LocalDateTime createdAt;

    // ===== Status enum constants =====
    public static final int STATUS_AVAILABLE = 1;
    public static final int STATUS_LOCKED = 2;
    public static final int STATUS_SOLD = 3;

    // ===== Attrs bitmap constants =====
    public static final int ATTR_WINDOW = 1;          // bit 0
    public static final int ATTR_AISLE = 2;           // bit 1
    public static final int ATTR_EMERGENCY_EXIT = 4;  // bit 2

    // ===== Attrs bitmap helper methods =====
    public boolean isWindow() {
        return attrs != null && (attrs & ATTR_WINDOW) != 0;
    }

    public boolean isAisle() {
        return attrs != null && (attrs & ATTR_AISLE) != 0;
    }

    public boolean isEmergencyExit() {
        return attrs != null && (attrs & ATTR_EMERGENCY_EXIT) != 0;
    }

    /** Build attrs bitmap from three booleans. */
    public static int buildAttrs(boolean isWindow, boolean isAisle, boolean isEmergencyExit) {
        int v = 0;
        if (isWindow) {
            v |= ATTR_WINDOW;
        }
        if (isAisle) {
            v |= ATTR_AISLE;
        }
        if (isEmergencyExit) {
            v |= ATTR_EMERGENCY_EXIT;
        }
        return v;
    }

    // ===== Status string conversion helpers (for API compatibility) =====
    /** Convert numeric status to legacy string representation. */
    public static String statusToString(Integer status) {
        if (status == null) {
            return null;
        }
        switch (status) {
            case STATUS_AVAILABLE: return "AVAILABLE";
            case STATUS_LOCKED: return "LOCKED";
            case STATUS_SOLD: return "SOLD";
            default: return "AVAILABLE";
        }
    }

    /** Convert legacy string status to numeric enum. */
    public static Integer statusFromString(String status) {
        if (status == null) {
            return STATUS_AVAILABLE;
        }
        switch (status.toUpperCase(java.util.Locale.ROOT)) {
            case "AVAILABLE": return STATUS_AVAILABLE;
            case "LOCKED": return STATUS_LOCKED;
            case "SOLD":
            case "BOOKED":
                return STATUS_SOLD;
            case "BLOCKED":
                return STATUS_LOCKED;
            default: return STATUS_AVAILABLE;
        }
    }
}
