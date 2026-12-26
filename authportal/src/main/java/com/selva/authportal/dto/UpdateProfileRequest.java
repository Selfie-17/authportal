package com.selva.authportal.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import lombok.*;

/**
 * DTO for user profile updates.
 * Only non-security fields (such as display name and avatar) may be modified.
 * Role and email modifications are strictly prohibited here.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateProfileRequest {

    @NotBlank(message = "Full name cannot be blank.")
    @Size(max = 100, message = "Full name is too long.")
    private String name;

    @Size(max = 512, message = "The picture address is too long.")
    @Pattern(regexp = "^$|https://[^\\s\"'<>]+", message = "The picture must be an https address.")
    private String profilePicture;

    private String branch;

    private String academicYear;

    private String section;
}
