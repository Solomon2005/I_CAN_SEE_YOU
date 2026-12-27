package ru.taskflow.auth;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class RegistrationService {
  private final UserRepository users;
  private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

  RegistrationService(UserRepository users) {
    this.users = users;
  }

  UserProfile register(Registration request) {
    if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
      throw new PasswordTooLong();
    }
    return users.create(
        request.email().toLowerCase(Locale.ROOT),
        encoder.encode(request.password()),
        request.fullName().strip());
  }
}
