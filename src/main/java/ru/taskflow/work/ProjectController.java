package ru.taskflow.work;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import ru.taskflow.auth.ApiError;

@RestController
@Transactional
@RequestMapping("/api/v1/projects")
class ProjectController {
  private final WorkStore store;
  private final JdbcTemplate db;

  ProjectController(WorkStore store) {
    this.store = store;
    this.db = store.db;
  }

  record Project(String name, String description) {
    void validate(boolean required) {
      if (required || name != null) WorkStore.text(name, 3, 100, "name");
      if (description != null) WorkStore.text(description, 0, 2000, "description");
    }
  }

  record Member(String email, String role) {
    void validate() {
      if (role == null || !Set.of("owner", "member", "viewer").contains(role))
        throw ApiError.invalid("role");
    }
  }

  private Map<String, Object> project(UUID id) {
    return store.one("select * from projects where id=?", id);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, Object> create(@RequestAttribute UUID user, @RequestBody Project input) {
    input.validate(true);
    var id = UUID.randomUUID();
    db.update(
        "insert into projects(id,name,description,owner_id) values(?,?,?,?)",
        id,
        input.name,
        input.description,
        user);
    db.update("insert into project_members(project_id,user_id,role) values(?,?,'owner')", id, user);
    return project(id);
  }

  @GetMapping
  public Map<String, Object> list(
      @RequestAttribute UUID user, @RequestParam Map<String, String> query) {
    var args = new ArrayList<Object>();
    args.add(user);
    String sql = "from projects p join project_members m on m.project_id=p.id where m.user_id=?";
    if (query.containsKey("q")) {
      sql += " and position(lower(?) in lower(p.name))>0";
      args.add(query.get("q"));
    }
    if (query.containsKey("archived")) {
      if (!Set.of("true", "false").contains(query.get("archived")))
        throw ApiError.invalid("archived");
      sql += " and p.is_archived=?";
      args.add(Boolean.valueOf(query.get("archived")));
    }
    return store.page("p.*", sql, "p.created_at desc,p.id", args, query);
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@RequestAttribute UUID user, @PathVariable UUID id) {
    store.access(user, id, false, false);
    return project(id);
  }

  @PatchMapping("/{id}")
  public Map<String, Object> edit(
      @RequestAttribute UUID user, @PathVariable UUID id, @RequestBody Project body) {
    store.access(user, id, true, true);
    body.validate(false);
    db.update(
        "update projects set name=coalesce(?,name),description=coalesce(?,description),updated_at=now() where id=?",
        body.name,
        body.description,
        id);
    return project(id);
  }

  @PostMapping("/{id}/archive")
  public Map<String, Object> archive(@RequestAttribute UUID user, @PathVariable UUID id) {
    store.access(user, id, true, true);
    db.update("update projects set is_archived=true,updated_at=now() where id=?", id);
    return project(id);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@RequestAttribute UUID user, @PathVariable UUID id) {
    store.access(user, id, true, true);
    db.update("delete from projects where id=?", id);
  }

  @GetMapping("/{id}/members")
  public List<Map<String, Object>> members(@RequestAttribute UUID user, @PathVariable UUID id) {
    store.access(user, id, false, false);
    return db.queryForList(
        "select m.*,u.email,u.full_name from project_members m join users u on u.id=m.user_id where project_id=? order by joined_at,user_id",
        id);
  }

  private Map<String, Object> member(UUID project, UUID target) {
    return store.one(
        "select * from project_members where project_id=? and user_id=?", project, target);
  }

  @GetMapping("/{id}/members/{target}")
  public Map<String, Object> getMember(
      @RequestAttribute UUID user, @PathVariable UUID id, @PathVariable UUID target) {
    store.access(user, id, false, false);
    return member(id, target);
  }

  @PostMapping("/{id}/members")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, Object> add(
      @RequestAttribute UUID user, @PathVariable UUID id, @RequestBody Member input) {
    store.access(user, id, true, true);
    input.validate();
    if (input.email == null) throw ApiError.invalid("email");
    var target =
        (UUID)
            store
                .one("select id from users where email=?", input.email.toLowerCase(Locale.ROOT))
                .get("id");
    if (db.queryForObject(
            "select count(*) from project_members where project_id=? and user_id=?",
            Integer.class,
            id,
            target)
        > 0) throw new ApiError(409, "already_member");
    db.update(
        "insert into project_members(project_id,user_id,role) values(?,?,?)",
        id,
        target,
        input.role);
    return member(id, target);
  }

  private void protectOwner(UUID id, UUID target, String role) {
    if ("owner".equals(member(id, target).get("role")) && !"owner".equals(role)) {
      var others =
          db.queryForList(
              "select user_id from project_members where project_id=? and role='owner' and user_id<>? order by joined_at,user_id",
              UUID.class,
              id,
              target);
      if (others.isEmpty()) throw new ApiError(409, "last_owner");
      db.update(
          "update projects set owner_id=?,updated_at=now() where id=? and owner_id=?",
          others.getFirst(),
          id,
          target);
    }
  }

  @PatchMapping("/{id}/members/{target}")
  public Map<String, Object> role(
      @RequestAttribute UUID user,
      @PathVariable UUID id,
      @PathVariable UUID target,
      @RequestBody Member input) {
    store.access(user, id, true, true);
    input.validate();
    protectOwner(id, target, input.role);
    db.update(
        "update project_members set role=? where project_id=? and user_id=?",
        input.role,
        id,
        target);
    return member(id, target);
  }

  @DeleteMapping("/{id}/members/{target}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(
      @RequestAttribute UUID user, @PathVariable UUID id, @PathVariable UUID target) {
    store.access(user, id, true, true);
    protectOwner(id, target, null);
    db.update(
        "update tasks set assignee_id=null,version=version+1,updated_at=now() where project_id=? and assignee_id=?",
        id,
        target);
    db.update("delete from project_members where project_id=? and user_id=?", id, target);
  }
}
