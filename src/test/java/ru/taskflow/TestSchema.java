package ru.taskflow;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

public class TestSchema {
  public static void create(JdbcTemplate db) throws java.io.IOException {
    var schema =
        new ClassPathResource("db/migration/V1__initial_schema.sql")
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
            .replace(
                "uuid PRIMARY KEY DEFAULT gen_random_uuid()",
                "uuid DEFAULT random_uuid() PRIMARY KEY")
            .replace("timestamptz", "timestamp with time zone")
            .replace("users (lower(email))", "users (email)")
            .replace("ON DELETE SET NULL (assignee_id)", "");
    for (String sql : schema.split(";")) if (!sql.isBlank()) db.execute(sql);
  }
}
