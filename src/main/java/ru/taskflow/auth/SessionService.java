package ru.taskflow.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SessionService {
  private final JdbcTemplate db;
  private final Tokens tokens;
  private final LoginLimit limit;
  private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);
  private final String dummy = bcrypt.encode(UUID.randomUUID().toString());

  SessionService(JdbcTemplate db, Tokens tokens, LoginLimit limit) {
    this.db = db;
    this.tokens = tokens;
    this.limit = limit;
  }

  private Map<String, Object> issue(UUID user, UUID family) {
    var now = Instant.now();
    var refresh = tokens.refresh();
    db.update(
        "insert into refresh_tokens(user_id,family_id,token_hash,expires_at) values(?,?,?,?)",
        user,
        family,
        Tokens.hash(refresh),
        Timestamp.from(now.plusSeconds(604800)));
    return Map.of(
        "access_token",
        tokens.access(user, now),
        "refresh_token",
        refresh,
        "expires_in",
        900,
        "token_type",
        "bearer");
  }

  @Transactional
  public Map<String, Object> login(String ip, String email, String password) {
    email = email.toLowerCase(Locale.ROOT);
    limit.check(ip + "/" + email, System.currentTimeMillis());
    var rows =
        db.queryForList(
            "select id,password_hash,is_active from users where email=? for update", email);
    String hash = rows.isEmpty() ? dummy : (String) rows.getFirst().get("password_hash");
    if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
        || !bcrypt.matches(password, hash)
        || rows.isEmpty()) throw new ApiError(401, "invalid_credentials");
    var user = rows.getFirst();
    if (!Boolean.TRUE.equals(user.get("is_active"))) throw new ApiError(403, "account_disabled");
    return issue((UUID) user.get("id"), UUID.randomUUID());
  }

  // Сначала блокируем пользователя, затем токен. Отзыв при повторном обмене должен сохраниться.
  @Transactional(noRollbackFor = ApiError.class)
  public Map<String, Object> rotate(String raw) {
    var hash = Tokens.hash(raw);
    var users =
        db.queryForList(
            """
                select id from users where is_active and id =
                (select user_id from refresh_tokens where token_hash=?) for update
                """,
            UUID.class,
            hash);
    if (users.isEmpty()) throw ApiError.unauthorized();
    var row =
        db.queryForMap(
            """
                select family_id, revoked_at, expires_at > current_timestamp as valid
                from refresh_tokens where token_hash=? for update
                """,
            hash);
    var family = (UUID) row.get("family_id");
    if (row.get("revoked_at") != null) {
      db.update(
          "update refresh_tokens set revoked_at=now() where family_id=? and revoked_at is null",
          family);
      throw ApiError.unauthorized();
    }
    if (!Boolean.TRUE.equals(row.get("valid"))) throw ApiError.unauthorized();
    logout(users.getFirst(), raw);
    return issue(users.getFirst(), family);
  }

  public void logout(UUID user, String raw) {
    db.update(
        "update refresh_tokens set revoked_at=now() where token_hash=? and user_id=?",
        Tokens.hash(raw),
        user);
  }
}
