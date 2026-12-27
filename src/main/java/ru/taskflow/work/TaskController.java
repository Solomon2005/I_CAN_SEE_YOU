package ru.taskflow.work;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import ru.taskflow.auth.ApiError;

@RestController
@Transactional
@RequestMapping("/api/v1")
class TaskController {
  private static final Map<String, Set<String>> NEXT =
      Map.of(
          "todo",
          Set.of("in_progress", "cancelled"),
          "in_progress",
          Set.of("todo", "done", "cancelled"),
          "done",
          Set.of("in_progress"),
          "cancelled",
          Set.of("todo"));
  private static final Set<String> PRIORITIES = Set.of("low", "medium", "high", "critical");
  private final WorkStore store;
  private final JdbcTemplate db;

  TaskController(WorkStore store) {
    this.store = store;
    db = store.db;
  }

  private static UUID uuid(Object value) {
    if (value == null) return null;
    try {
      return UUID.fromString(value.toString());
    } catch (IllegalArgumentException ex) {
      throw ApiError.invalid("assignee_id");
    }
  }

  private static OffsetDateTime date(Object value, String field) {
    if (value == null) return null;
    try {
      String s = value.toString();
      if (s.length() == 10) return LocalDate.parse(s).atStartOfDay().atOffset(ZoneOffset.UTC);
      return OffsetDateTime.parse(s);
    } catch (DateTimeException ex) {
      throw ApiError.invalid(field);
    }
  }

  private static String string(Map<String, Object> body, String key, String fallback) {
    Object value = body.getOrDefault(key, fallback);
    if (value instanceof String text) return text;
    throw ApiError.invalid(key);
  }

  private Map<String, Object> task(UUID id) {
    return store.one("select * from tasks where id=? and deleted_at is null", id);
  }

  @GetMapping("/tasks/{id}")
  public Map<String, Object> get(@RequestAttribute UUID user, @PathVariable UUID id) {
    var row = task(id);
    store.access(user, (UUID) row.get("project_id"), false, false);
    return row;
  }

  @PostMapping("/projects/{project}/tasks")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, Object> create(
      @RequestAttribute UUID user,
      @PathVariable UUID project,
      @RequestBody Map<String, Object> body) {
    store.access(user, project, true, false);
    return save(user, project, UUID.randomUUID(), body, Map.of());
  }

  @PatchMapping("/tasks/{id}")
  public Map<String, Object> patch(
      @RequestAttribute UUID user, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
    var old = task(id);
    UUID project = (UUID) old.get("project_id");
    store.access(user, project, true, false);
    if (!(body.get("version") instanceof Integer)) throw ApiError.invalid("version");
    if (!old.get("version").equals(body.get("version")))
      throw new ApiError(409, "version_conflict");
    return save(user, project, id, body, old);
  }

  private Map<String, Object> save(
      UUID user, UUID project, UUID id, Map<String, Object> body, Map<String, Object> old) {
    String title =
        WorkStore.text(string(body, "title", (String) old.get("title")), 1, 200, "title");
    String status = string(body, "status", (String) old.getOrDefault("status", "todo"));
    String priority = string(body, "priority", (String) old.getOrDefault("priority", "medium"));
    if (!NEXT.containsKey(status)) throw ApiError.invalid("status");
    if (!PRIORITIES.contains(priority)) throw ApiError.invalid("priority");
    if (!old.isEmpty()
        && !status.equals(old.get("status"))
        && !NEXT.get(old.get("status")).contains(status))
      throw new ApiError(409, "invalid_status_transition");
    Object description = body.getOrDefault("description", old.get("description"));
    if (description != null && !(description instanceof String))
      throw ApiError.invalid("description");
    UUID assignee = uuid(body.getOrDefault("assignee_id", old.get("assignee_id")));
    if (assignee != null
        && db.queryForObject(
                "select count(*) from project_members where project_id=? and user_id=?",
                Integer.class,
                project,
                assignee)
            == 0) throw ApiError.invalid("assignee_id");
    Object due =
        body.containsKey("due_date") ? date(body.get("due_date"), "due_date") : old.get("due_date");
    if (old.isEmpty()) {
      db.update(
          """
                    insert into tasks(id,project_id,creator_id,title,description,status,priority,assignee_id,due_date)
                    values(?,?,?,?,?,?,?,?,?)
                    """,
          id,
          project,
          user,
          title,
          description,
          status,
          priority,
          assignee,
          due);
    } else if (db.update(
            """
                    update tasks set title=?,description=?,status=?,priority=?,assignee_id=?,due_date=?,
                    version=version+1,updated_at=now() where id=? and version=? and deleted_at is null
                    """,
            title,
            description,
            status,
            priority,
            assignee,
            due,
            id,
            old.get("version"))
        != 1) {
      throw new ApiError(409, "version_conflict");
    }
    return task(id);
  }

  @DeleteMapping("/tasks/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@RequestAttribute UUID user, @PathVariable UUID id) {
    var row = task(id);
    String role = store.access(user, (UUID) row.get("project_id"), true, false);
    if (!role.equals("owner") && !user.equals(row.get("creator_id"))) throw ApiError.forbidden();
    if (db.update(
            "update tasks set deleted_at=now(),updated_at=now(),version=version+1 where id=? and deleted_at is null",
            id)
        == 0) throw ApiError.missing();
  }

  private String order(String sort) {
    var parts = new ArrayList<String>();
    for (String column : sort.split(",", -1)) {
      boolean desc = column.startsWith("-");
      String field = desc ? column.substring(1) : column;
      String sql =
          switch (field) {
            case "created_at", "updated_at", "title", "due_date" -> "t." + field;
            case "priority" ->
                "case t.priority when 'critical' then 4 when 'high' then 3 when 'medium' then 2 else 1 end";
            default -> throw ApiError.invalid("sort");
          };
      parts.add(sql + (desc ? " desc" : " asc"));
    }
    parts.add("t.id");
    return String.join(",", parts);
  }

  @GetMapping("/projects/{project}/tasks")
  public Map<String, Object> list(
      @RequestAttribute UUID user,
      @PathVariable UUID project,
      @RequestParam Map<String, String> q) {
    var args = new ArrayList<Object>();
    args.add(project);
    String from =
        "from tasks t left join users u on t.assignee_id=u.id where t.deleted_at is null and t.project_id=?";
    if (q.containsKey("status")) {
      var values = Arrays.asList(q.get("status").split(",", -1));
      if (!NEXT.keySet().containsAll(values)) throw ApiError.invalid("status");
      from +=
          " and t.status in (" + String.join(",", Collections.nCopies(values.size(), "?")) + ")";
      args.addAll(values);
    }
    if (q.containsKey("priority")) {
      if (!PRIORITIES.contains(q.get("priority"))) throw ApiError.invalid("priority");
      from += " and t.priority=?";
      args.add(q.get("priority"));
    }
    if (q.containsKey("assignee_id")) {
      from += " and t.assignee_id=?";
      args.add(uuid(q.get("assignee_id")));
    }
    if (q.containsKey("q")) {
      from += " and position(lower(?) in lower(t.title))>0";
      args.add(q.get("q"));
    }
    if (q.containsKey("due_before")) {
      from += " and t.due_date<?";
      args.add(date(q.get("due_before"), "due_before"));
    }
    if (q.containsKey("due_after")) {
      from += " and t.due_date>?";
      args.add(date(q.get("due_after"), "due_after"));
    }
    // A missing membership yields no row, distinct from an empty project.
    var countArgs = new ArrayList<>(args);
    countArgs.add(project);
    countArgs.add(user);
    var count =
        store.one(
            "select (select count(*) "
                + from
                + ") as total "
                + "from project_members where project_id=? and user_id=?",
            countArgs.toArray());
    return store.page(
        "t.*,u.full_name as assignee_name",
        from,
        order(q.getOrDefault("sort", "-created_at")),
        args,
        q,
        ((Number) count.get("total")).longValue());
  }
}
