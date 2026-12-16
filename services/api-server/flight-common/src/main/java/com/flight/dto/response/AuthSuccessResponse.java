package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Public user information returned after successful authentication.
 *
 * <p>Tokens are intentionally omitted from this DTO; they are transmitted
 * to the client via HttpOnly cookies instead of the response body.</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthSuccessResponse {

    private String publicId;
    private String username;
    private String role;
    private String memberLevel;
    private Integer miles;
    private String avatarUrl;
}
