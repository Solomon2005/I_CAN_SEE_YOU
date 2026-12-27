package ru.taskflow.work;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import ru.taskflow.auth.ApiError;

@RestController
@Transactional
@RequestMapping("/api/v1")
class CommentController {
  private final WorkStore store;

  CommentController(WorkStore store) {
    this.store = store;
  }

  record Comment(String body) {}

  private String access(UUID user, UUID task, boolean write) {
    var row = store.one("select project_id from tasks where id=? and deleted_at is null", task);
    var role = store.access(user, (UUID) row.get("project_id"), write, false);
    if (write) store.one("select id from tasks where id=? and deleted_at is null for update", task);
    return role;
  }

  private Map<String, Object> comment(UUID id) {
    return store.one("select * from comments where id=?", id);
  }

  @PostMapping("/tasks/{task}/comments")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, Object> create(
      @RequestAttribute UUID user, @PathVariable UUID task, @RequestBody Comment body) {
    access(user, task, true);
    var id = UUID.randomUUID();
    store.db.update(
        "insert into comments(id,task_id,author_id,body) values(?,?,?,?)",
        id,
        task,
        user,
        WorkStore.text(body.body, 1, 2000, "body"));
    return comment(id);
  }

  @GetMapping("/tasks/{task}/comments")
  public Map<String, Object> list(
      @RequestAttribute UUID user,
      @PathVariable UUID task,
      @RequestParam Map<String, String> query) {
    access(user, task, false);
    return store.page("*", "from comments where task_id=?", "created_at,id", List.of(task), query);
  }

  @GetMapping("/comments/{id}")
  public Map<String, Object> get(@RequestAttribute UUID user, @PathVariable UUID id) {
    var row = comment(id);
    access(user, (UUID) row.get("task_id"), false);
    return row;
  }

  @PatchMapping("/comments/{id}")
  public Map<String, Object> patch(
      @RequestAttribute UUID user, @PathVariable UUID id, @RequestBody Comment body) {
    var row = comment(id);
    access(user, (UUID) row.get("task_id"), true);
    if (!user.equals(row.get("author_id"))) throw ApiError.forbidden();
    store.db.update(
        "update comments set body=?,updated_at=now() where id=?",
        WorkStore.text(body.body, 1, 2000, "body"),
        id);
    return comment(id);
  }

  @DeleteMapping("/comments/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@RequestAttribute UUID user, @PathVariable UUID id) {
    var row = comment(id);
    var role = access(user, (UUID) row.get("task_id"), true);
    if (!role.equals("owner") && !user.equals(row.get("author_id"))) throw ApiError.forbidden();
    if (store.db.update("delete from comments where id=?", id) == 0) throw ApiError.missing();
  }
}
