package ru.taskflow.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

public record UserProfile(
    UUID id, String email, @JsonProperty("full_name") String fullName, String role) {}
