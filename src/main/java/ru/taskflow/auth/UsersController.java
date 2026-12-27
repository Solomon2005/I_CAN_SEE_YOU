package ru.taskflow.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class UsersController {
  private static final String PUBLIC =
      "select id,email,full_name,role,is_active,created_at,updated_at from users";
  private final JdbcTemplate db;
  private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);

  UsersController(JdbcTemplate db) {
    this.db = db;
  }

  record Change(
      @Size(min = 1, max = 100) String full_name,
      String current_password,
      @Size(min = 8) @Pattern(regexp = "(?s)(?=.*\\p{L})(?=.*[0-9]).*") String new_password) {}

  record Active(@NotNull Boolean is_active) {}

  @GetMapping("/users/me")
  public Map<String, Object> me(@RequestAttribute UUID user) {
    var result = db.queryForList(PUBLIC + " where id=?", user);
    if (result.isEmpty()) throw ApiError.missing();
    return result.getFirst();
  }

  private void revoke(UUID user) {
    db.update(
        "update refresh_tokens set revoked_at=now() where user_id=? and revoked_at is null", user);
  }

  @PatchMapping("/users/me")
  @Transactional
  public Map<String, Object> change(@RequestAttribute UUID user, @Valid @RequestBody Change body) {
    var hash =
        db.queryForObject(
            "select password_hash from users where id=? for update", String.class, user);
    if (body.full_name() != null && body.full_name().isBlank()) throw ApiError.invalid("full_name");
    if (body.new_password() != null) {
      if (body.current_password() == null
          || body.current_password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
          || !bcrypt.matches(body.current_password(), hash))
        throw ApiError.invalid("current_password");
      if (body.new_password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
        throw ApiError.invalid("new_password");
      hash = bcrypt.encode(body.new_password());
      revoke(user);
    }
    db.update(
        "update users set full_name=coalesce(?,full_name),password_hash=?,updated_at=now() where id=?",
        body.full_name(),
        hash,
        user);
    return me(user);
  }

  @GetMapping("/admin/users")
  public Map<String, Object> list(
      @RequestAttribute boolean admin,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int page_size) {
    if (!admin) throw ApiError.forbidden();
    if (page < 1 || page_size < 1 || page_size > 100) throw ApiError.invalid("page");
    return Map.of(
        "items",
        db.queryForList(
            PUBLIC + " order by created_at,id limit ? offset ?",
            page_size,
            (page - 1L) * page_size),
        "total",
        db.queryForObject("select count(*) from users", Long.class),
        "page",
        page,
        "page_size",
        page_size);
  }

  @PatchMapping("/admin/users/{id}")
  @Transactional
  public Map<String, Object> block(
      @RequestAttribute boolean admin, @PathVariable UUID id, @Valid @RequestBody Active body) {
    if (!admin) throw ApiError.forbidden();
    if (db.update("update users set is_active=?,updated_at=now() where id=?", body.is_active(), id)
        == 0) throw ApiError.missing();
    if (!body.is_active()) revoke(id);
    return me(id);
  }
}
