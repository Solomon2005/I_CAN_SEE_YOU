package ru.taskflow.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class SessionsTest {
  private final Tokens tokens = new Tokens(Base64.getEncoder().encodeToString(new byte[32]));

  @Test
  void signaturesAndExpiration() {
    var id = UUID.randomUUID();
    var header = "Bearer " + tokens.access(id, Instant.now());
    assertEquals(id, tokens.verify(header));
    assertEquals(401, assertThrows(ApiError.class, () -> tokens.verify(header + "Z")).status);
    assertThrows(ApiError.class, () -> tokens.verify("Bearer junk"));
    var expired = "Bearer " + tokens.access(id, Instant.now().minusSeconds(901));
    assertEquals("token_expired", assertThrows(ApiError.class, () -> tokens.verify(expired)).code);
  }

  @Test
  void slidingWindow() {
    var limit = new LoginLimit();
    for (int i = 0; i < 5; i++) limit.check("a", i);
    assertEquals(429, assertThrows(ApiError.class, () -> limit.check("a", 59999)).status);
    limit.check("b", 59999);
    limit.check("a", 60000);
  }

  @Test
  void rotationReplayLogoutAndBlocking() {
    var db =
        new JdbcTemplate(
            new DriverManagerDataSource(
                "jdbc:h2:mem:"
                    + UUID.randomUUID()
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"));
    db.execute(
        "create table users(id uuid primary key,email varchar,password_hash varchar,is_active boolean,full_name varchar,role varchar,created_at timestamp,updated_at timestamp)");
    db.execute(
        "create table refresh_tokens(user_id uuid,family_id uuid,token_hash varchar,expires_at timestamp,revoked_at timestamp)");
    var id = UUID.randomUUID();
    db.update(
        "insert into users(id,email,password_hash,is_active) values(?,?,?,true)",
        id,
        "a@b.co",
        new BCryptPasswordEncoder().encode("password1"));
    var service = new SessionService(db, tokens, new LoginLimit());
    var first = (String) service.login("local", "A@b.co", "password1").get("refresh_token");
    assertNotEquals(
        first, db.queryForObject("select token_hash from refresh_tokens", String.class));
    var second = (String) service.rotate(first).get("refresh_token");
    assertThrows(ApiError.class, () -> service.rotate(first));
    assertThrows(ApiError.class, () -> service.rotate(second));
    var next = (String) service.login("local", "a@b.co", "password1").get("refresh_token");
    service.logout(id, next);
    assertThrows(ApiError.class, () -> service.rotate(next));
    var users = new UsersController(db);
    assertThrows(ApiError.class, () -> users.list(false, 1, 20));
    users.block(true, id, new UsersController.Active(false));
    assertEquals(
        403,
        assertThrows(ApiError.class, () -> service.login("local", "a@b.co", "password1")).status);
  }
}
