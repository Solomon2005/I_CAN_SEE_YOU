package ru.taskflow.health;

import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/health", "/api/v1/health"})
public class HealthController {
  private final DataSource database;

  public HealthController(DataSource database) {
    this.database = database;
  }

  @GetMapping
  public Map<String, String> health() {
    return Map.of("status", "ok");
  }

  @GetMapping("/ready")
  public ResponseEntity<Map<String, String>> ready() {
    try (var connection = database.getConnection()) {
      if (connection.isValid(2)) {
        return ResponseEntity.ok(health());
      }
    } catch (SQLException ignored) {
      // Клиенту не передаём параметры подключения и текст ошибки БД.
    }
    return ResponseEntity.status(503).body(Map.of("status", "unavailable"));
  }
}
