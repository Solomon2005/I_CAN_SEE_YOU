package ru.taskflow.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
class SessionController {
  private final SessionService sessions;

  SessionController(SessionService sessions) {
    this.sessions = sessions;
  }

  record Login(@NotBlank @Size(max = 254) String email, @NotBlank String password) {}

  record Refresh(@NotBlank String refresh_token) {}

  @PostMapping("/login")
  Map<String, Object> login(@Valid @RequestBody Login body, HttpServletRequest request) {
    return sessions.login(request.getRemoteAddr(), body.email(), body.password());
  }

  @PostMapping("/refresh")
  Map<String, Object> refresh(@Valid @RequestBody Refresh body) {
    return sessions.rotate(body.refresh_token());
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void logout(@RequestAttribute UUID user, @Valid @RequestBody Refresh body) {
    sessions.logout(user, body.refresh_token());
  }
}
