package ru.taskflow.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.*;

public record Registration(
    @NotBlank @Email @Size(max = 254) String email,
    @NotBlank
        @Size(min = 8)
        @Pattern(regexp = "(?s)(?=.*\\p{L})(?=.*[0-9]).*")
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        String password,
    @NotBlank @Size(max = 100) @JsonProperty("full_name") String fullName) {
  @Override
  public String toString() {
    return "Registration[redacted]";
  }
}
