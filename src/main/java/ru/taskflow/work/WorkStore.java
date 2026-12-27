package ru.taskflow.work;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.taskflow.auth.ApiError;

@Service
class WorkStore {
  final JdbcTemplate db;

  WorkStore(JdbcTemplate db) {
    this.db = db;
  }

  Map<String, Object> one(String sql, Object... args) {
    var rows = db.queryForList(sql, args);
    if (rows.isEmpty()) throw ApiError.missing();
    return rows.getFirst();
  }

  String access(UUID user, UUID project, boolean write, boolean owner) {
    var row =
        one(
            """
                select m.role,p.is_archived from projects p join project_members m on p.id=m.project_id
                where p.id=? and m.user_id=?
                """
                + (write ? " for update" : ""),
            project,
            user);
    var role = (String) row.get("role");
    if (write && Boolean.TRUE.equals(row.get("is_archived")))
      throw new ApiError(409, "project_archived");
    if ((owner && !"owner".equals(role)) || (write && "viewer".equals(role)))
      throw ApiError.forbidden();
    return role;
  }

  static int number(Map<String, String> params, String key, int fallback) {
    try {
      int value = Integer.parseInt(params.getOrDefault(key, String.valueOf(fallback)));
      if (value < 1 || (key.equals("page_size") && value > 100)) throw ApiError.invalid(key);
      return value;
    } catch (NumberFormatException e) {
      throw ApiError.invalid(key);
    }
  }

  Map<String, Object> page(
      String columns, String from, String order, List<Object> args, Map<String, String> query) {
    long total = db.queryForObject("select count(*) " + from, Long.class, args.toArray());
    return page(columns, from, order, args, query, total);
  }

  Map<String, Object> page(
      String columns,
      String from,
      String order,
      List<Object> args,
      Map<String, String> query,
      long total) {
    int page = number(query, "page", 1), size = number(query, "page_size", 20);
    var values = new ArrayList<>(args);
    values.add(size);
    values.add((page - 1L) * size);
    var items =
        db.queryForList(
            "select " + columns + " " + from + " order by " + order + " limit ? offset ?",
            values.toArray());
    return Map.of("items", items, "total", total, "page", page, "page_size", size);
  }

  static String text(String value, int min, int max, String field) {
    if (value == null || value.strip().length() < min || value.length() > max)
      throw ApiError.invalid(field);
    return value;
  }
}
