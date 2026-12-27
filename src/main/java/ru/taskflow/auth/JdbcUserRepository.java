package ru.taskflow.auth;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcUserRepository implements UserRepository {
  private final JdbcClient jdbc;

  JdbcUserRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public UserProfile create(String email, String hash, String fullName) {
    UUID id = UUID.randomUUID();
    try {
      jdbc.sql("insert into users(id,email,password_hash,full_name,role) values(?,?,?,?,'user')")
          .params(id, email, hash, fullName)
          .update();
      return new UserProfile(id, email, fullName, "user");
    } catch (org.springframework.dao.DuplicateKeyException duplicate) {
      throw new EmailTaken();
    }
  }
}
