package ru.taskflow.auth;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
class RegistrationController {
  private final RegistrationService service;

  RegistrationController(RegistrationService service) {
    this.service = service;
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  UserProfile register(@Valid @RequestBody(required = false) Registration request) {
    if (request == null) throw new MissingRegistration();
    return service.register(request);
  }
}
