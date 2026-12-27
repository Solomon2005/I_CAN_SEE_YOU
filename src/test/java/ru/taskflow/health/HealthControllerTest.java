package ru.taskflow.health;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.AbstractDataSource;

class HealthControllerTest {
  private boolean closed;
  private boolean requested;

  private HealthController controller(boolean available) {
    return new HealthController(
        new AbstractDataSource() {
          @Override
          public Connection getConnection() throws SQLException {
            requested = true;
            if (!available) throw new SQLException();
            return (Connection)
                Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) ->
                        switch (method.getName()) {
                          case "isValid" -> !closed;
                          case "close" -> {
                            closed = true;
                            yield null;
                          }
                          default -> throw new UnsupportedOperationException(method.getName());
                        });
          }

          @Override
          public Connection getConnection(String user, String password) throws SQLException {
            return getConnection();
          }
        });
  }

  @Test
  void livenessDoesNotDependOnDatabase() {
    assertEquals("ok", controller(false).health().get("status"));
    assertFalse(requested);
  }

  @Test
  void validConnectionIsReleased() {
    assertEquals(200, controller(true).ready().getStatusCode().value());
    assertTrue(closed);
  }

  @Test
  void databaseUnavailable() {
    assertEquals(503, controller(false).ready().getStatusCode().value());
  }
}
