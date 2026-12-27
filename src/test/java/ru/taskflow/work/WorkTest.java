package ru.taskflow.work;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.taskflow.auth.ApiError;

class WorkTest {
  final UUID owner = UUID.randomUUID(), member = UUID.randomUUID(), guest = UUID.randomUUID();
  final JdbcTemplate db =
      new JdbcTemplate(
          new SingleConnectionDataSource(
              "jdbc:h2:mem:"
                  + UUID.randomUUID()
                  + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=0",
              true));
  final WorkStore store = new WorkStore(db);
  final ProjectController projects = new ProjectController(store);
  UUID id;
  final TaskController tasks = new TaskController(store);
  final CommentController comments = new CommentController(store);

  @AfterEach
  void close() {
    ((SingleConnectionDataSource) db.getDataSource()).destroy();
  }

  private UUID task() {
    return (UUID)
        tasks
            .create(member, id, Map.of("title", "Login bug", "assignee_id", member.toString()))
            .get("id");
  }

  @Test
  void lifecycle() {
    UUID t = task();
    assertThrows(ApiError.class, () -> tasks.get(guest, t));
    assertThrows(
        ApiError.class, () -> tasks.patch(owner, t, Map.of("version", 1, "status", "done")));
    assertEquals(
        2, tasks.patch(member, t, Map.of("version", 1, "status", "in_progress")).get("version"));
    assertThrows(
        ApiError.class, () -> tasks.patch(owner, t, Map.of("version", 1, "title", "stale")));
    assertEquals(
        "done", tasks.patch(member, t, Map.of("version", 2, "status", "done")).get("status"));
    projects.remove(owner, id, member);
    assertNull(tasks.get(owner, t).get("assignee_id"));
    tasks.delete(owner, t);
    assertThrows(ApiError.class, () -> tasks.get(owner, t));
    assertEquals(0L, tasks.list(owner, id, Map.of()).get("total"));
  }

  @Test
  void filters() {
    task();
    tasks.create(
        owner,
        id,
        Map.of("title", "Critical bug", "priority", "critical", "due_date", "2026-12-10"));
    var result =
        tasks.list(
            member,
            id,
            Map.of(
                "q",
                "BUG",
                "status",
                "todo,in_progress",
                "sort",
                "-priority,created_at",
                "page_size",
                "1"));
    assertEquals(2L, result.get("total"));
    assertEquals(
        "critical", ((Map<?, ?>) ((List<?>) result.get("items")).getFirst()).get("priority"));
    assertEquals(1L, tasks.list(owner, id, Map.of("due_before", "2026-12-11")).get("total"));
    assertThrows(ApiError.class, () -> tasks.list(owner, id, Map.of("sort", "password")));
    assertThrows(ApiError.class, () -> tasks.list(owner, id, Map.of("page_size", "101")));
    assertThrows(
        ApiError.class, () -> tasks.create(member, id, Map.of("title", "T", "assignee_id", guest)));
  }

  @Test
  void commentRights() {
    UUID t = task();
    var body = new CommentController.Comment("Hello");
    var c = (UUID) comments.create(member, t, body).get("id");
    assertThrows(ApiError.class, () -> comments.patch(owner, c, body));
    assertThrows(ApiError.class, () -> comments.list(guest, t, Map.of()));
    comments.delete(owner, c);
    assertEquals(0L, comments.list(member, t, Map.of()).get("total"));
    projects.role(owner, id, member, new ProjectController.Member(null, "viewer"));
    assertThrows(ApiError.class, () -> comments.create(member, t, body));
    assertThrows(ApiError.class, () -> tasks.delete(member, t));
    tasks.delete(owner, t);
    assertThrows(ApiError.class, () -> comments.create(owner, t, body));
  }

  @BeforeEach
  void setup() throws Exception {
    // Только для изолированных тестов. Flyway использует оригинал на PostgreSQL.
    ru.taskflow.TestSchema.create(db);
    for (var user : List.of(owner, member, guest))
      db.update(
          "insert into users(id,email,password_hash,full_name) values(?,?,'test','user')",
          user,
          user + "@test.local");
    id = (UUID) projects.create(owner, new ProjectController.Project("Alpha", null)).get("id");
    projects.add(owner, id, new ProjectController.Member(member + "@test.local", "member"));
  }

  @Test
  void accessAndArchive() {
    assertEquals(2, projects.members(member, id).size());
    assertEquals(1L, projects.list(member, Map.of("q", "ALP")).get("total"));
    assertThrows(ApiError.class, () -> projects.get(guest, id));
    assertThrows(ApiError.class, () -> projects.archive(member, id));
    projects.archive(owner, id);
    assertEquals(true, projects.get(member, id).get("is_archived"));
    assertThrows(ApiError.class, () -> projects.remove(owner, id, member));
  }

  @Test
  void transfer() {
    assertThrows(ApiError.class, () -> projects.remove(owner, id, owner));
    projects.role(owner, id, member, new ProjectController.Member(null, "owner"));
    projects.remove(owner, id, owner);
    assertEquals(member, projects.get(member, id).get("owner_id"));
    assertThrows(ApiError.class, () -> projects.get(owner, id));
  }
}
