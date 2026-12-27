package ru.taskflow.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RegistrationTest {
  private static final String VALID =
      """
            {"email":"User@test.local","password":"testing123","full_name":"Иван","role":"admin"}
            """;
  private final Map<String, String> hashes = new HashMap<>();
  private final UserRepository users =
      (email, hash, name) -> {
        if (hashes.putIfAbsent(email, hash) != null) throw new EmailTaken();
        return new UserProfile(UUID.randomUUID(), email, name, "user");
      };
  private final MockMvc api =
      MockMvcBuilders.standaloneSetup(new RegistrationController(new RegistrationService(users)))
          .setControllerAdvice(new RegistrationErrors())
          .build();

  private ResultActions register(String data) throws Exception {
    return api.perform(post("/api/v1/auth/register").contentType("application/json").content(data));
  }

  @Test
  void createsOrdinaryUserAndRejectsDuplicate() throws Exception {
    register(VALID)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.email").value("user@test.local"))
        .andExpect(jsonPath("$.role").value("user"))
        .andExpect(jsonPath("$.full_name").value("Иван"))
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.password").doesNotExist())
        .andExpect(jsonPath("$.password_hash").doesNotExist());
    assertTrue(new BCryptPasswordEncoder().matches("testing123", hashes.get("user@test.local")));
    register(VALID.replace("User", "user"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("email_taken"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "abc1",
        "abcdefgh",
        "12345678",
        "пароль123456789012345678901234567890123456789012345678901234567890123456789"
      })
  void badPassword(String password) throws Exception {
    register(VALID.replace("testing123", password))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error.details[0].field").value("password"));
    assertTrue(hashes.isEmpty());
  }

  @Test
  void invalidInput() throws Exception {
    register(VALID.replace("User@test.local", "invalid"))
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error.details[0].field").value("email"));
    register("{}")
        .andExpect(status().is(422))
        .andExpect(jsonPath("$.error.details.length()").value(3));
    register("{").andExpect(status().isBadRequest());
    assertTrue(hashes.isEmpty());
  }
}
