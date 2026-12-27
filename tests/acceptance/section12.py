"""TaskFlow section 12. Run only on a disposable taskflow129 stack."""

import json
import os
import secrets
import subprocess
import sys
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path
from threading import Barrier
from urllib.parse import quote

BASE = os.getenv("BASE_URL", "http://127.0.0.1:18091/api/v1")
if BASE != "http://127.0.0.1:18091/api/v1" or not __debug__:
    raise RuntimeError("Use taskflow129 on port 18091 and enable assertions")
COMPOSE = ["docker", "compose", "-p", "taskflow129"]
REG, LOGIN, REF, ME, ADM, PR = (
    "/auth/register",
    "/auth/login",
    "/auth/refresh",
    "/users/me",
    "/admin/users",
    "/projects",
)


def compose(*args):
    return subprocess.check_output(
        COMPOSE + list(args), text=True, encoding="utf8", timeout=60
    ).strip()


def sql(query):
    return compose(
        "exec",
        "-T",
        "db",
        "psql",
        "-XAtq",
        "-v",
        "ON_ERROR_STOP=1",
        "-U",
        "taskflow",
        "-d",
        "taskflow",
        "-c",
        query,
    )


def request(
    path, method="GET", body=None, token=None, status=200, code=None, headers=None, root=False
):
    conn = HTTPConnection("127.0.0.1", 18091, timeout=25)
    h = {"Content-Type": "application/json", **(headers or {})}
    if token:
        h["Authorization"] = "Bearer " + token
    data = body if isinstance(body, bytes) or body is None else json.dumps(body).encode()
    try:
        conn.request(method, ("" if root else "/api/v1") + path, data, h)
        r = conn.getresponse()
        raw = r.read()
        result = json.loads(raw) if raw else {}
        assert r.status in (status if isinstance(status, tuple) else (status,)), (
            method,
            path,
            r.status,
            status,
        )
        assert b'"password_hash"' not in raw and b'"token_hash"' not in raw
        if 400 <= r.status < 500 or r.status == 500:
            err = result["error"]
            assert err["code"] and err["message"]
            if code:
                assert err["code"] == code, (path, err["code"], code)
        return result, r.status, r.headers
    finally:
        conn.close()


def account():
    return dict(
        email=f"user_{uuid.uuid4().hex}@test.local",
        password=secrets.token_hex(14) + "a1",
        full_name="Test",
    )


class User:
    def __init__(self, admin=False):
        self.data = account()
        self.id = str(uuid.UUID(request(REG, "POST", self.data, status=201)[0]["id"]))
        if admin:
            assert (
                sql(f"update users set role='admin' where id='{self.id}' returning id") == self.id
            )
        self.pair = request(LOGIN, "POST", self.data)[0]
        self.token = self.pair["access_token"]
        self.refresh = dict(refresh_token=self.pair["refresh_token"])

    def call(self, path, method="GET", body=None, status=200, code=None):
        return request(path, method, body, self.token, status, code)[0]

    def create(self, path, **body):
        return self.call(path, "POST", body, 201)


def auth(n):
    a = account()
    if n in (1, 2, 7):
        if n == 2:
            a["email"] = a["email"].upper()
        if n == 7:
            a["role"] = "admin"
        data = request(REG, "POST", a, status=201)[0]
        assert data["id"] and data["email"] == a["email"].lower()
        assert (
            data["role"] == "user"
            and data["full_name"] == a["full_name"]
            and "password" not in data
        )
    elif n == 3:
        request(REG, "POST", a, status=201)
        request(REG, "POST", dict(a, email=a["email"].upper()), status=409, code="email_taken")
    elif n == 4:
        err = request(REG, "POST", dict(a, email="not-an-email"), status=422)[0]["error"]
        assert any(d["field"] == "email" for d in err["details"])
    elif n == 5:
        for password in ("abc123", "abcdefgh", "12345678"):
            request(REG, "POST", dict(a, password=password), status=422)
    elif n == 6:
        for payload in (None, {}):
            err = request(REG, "POST", payload, status=422)[0]["error"]
            assert {d["field"] for d in err["details"]} == set(a)
    elif n == 11:
        request(ME, status=401)
    elif n == 18:
        request(REG, "POST", a, status=201)
        for i in range(6):
            _, _, h = request(
                LOGIN,
                "POST",
                dict(a, password="wrong"),
                status=429 if i == 5 else 401,
                code="rate_limited" if i == 5 else "invalid_credentials",
            )
        assert int(h["Retry-After"]) > 0
    else:
        u = User()
        if n == 8:
            assert (
                u.token
                and u.refresh["refresh_token"]
                and u.pair["token_type"] == "bearer"
                and u.pair["expires_in"] == 900
            )
        elif n == 9:
            errors = [
                request(LOGIN, "POST", d, status=401, code="invalid_credentials")[0]["error"][
                    "message"
                ]
                for d in (dict(u.data, password="wrong"), a)
            ]
            assert errors[0] == errors[1]
        elif n == 10:
            User(True).call(ADM + "/" + u.id, "PATCH", {"is_active": False})
            request(LOGIN, "POST", u.data, status=403, code="account_disabled")
        elif n == 12:
            prefix, signature = u.token.rsplit(".", 1)
            for bad in (
                "junk",
                prefix + "." + ("A" if signature[0] != "A" else "B") + signature[1:],
            ):
                request(ME, token=bad, status=401)
        elif n in (14, 15, 16):
            if n == 16:
                u.call("/auth/logout", "POST", u.refresh, 204)
            else:
                pair = request(REF, "POST", u.refresh)[0]
                assert (
                    pair["access_token"] != u.token
                    and pair["refresh_token"] != u.refresh["refresh_token"]
                )
            request(REF, "POST", u.refresh, status=401)
            if n == 15:
                request(REF, "POST", {"refresh_token": pair["refresh_token"]}, status=401)
        elif n == 17:
            assert (
                sql(
                    f"select password_hash like '$2%' or password_hash like '$argon2%' from users where id='{u.id}'"
                )
                == "t"
            )
        else:
            raise ValueError(n)


def users(n):
    u = User()
    old = u.call(ME)
    assert old["id"] == u.id and old["email"] == u.data["email"]
    if n == 2:
        new = u.call(ME, "PATCH", {"full_name": "Updated"})
        assert new["full_name"] == "Updated" and new["updated_at"] != old["updated_at"]
    elif n == 3:
        u.call(ME, "PATCH", {"full_name": "a" * 101}, 422)
    elif n in (4, 5, 6):
        new = secrets.token_hex(12) + "a1"
        u.call(
            ME,
            "PATCH",
            dict(current_password="wrong" if n == 4 else u.data["password"], new_password=new),
            422 if n == 4 else 200,
        )
        request(LOGIN, "POST", u.data, status=200 if n == 4 else 401)
        if n != 4:
            request(LOGIN, "POST", dict(u.data, password=new))
            request(REF, "POST", u.refresh, status=401)
    elif n == 7:
        u.call(ME, "PATCH", dict(role="admin", email=account()["email"]), (200, 422))
        assert u.call(ME)["role"] == "user" and u.call(ME)["email"] == old["email"]
    elif n == 8:
        u.call(ADM, status=403)
    elif n == 9:
        page = User(True).call(ADM + "?page_size=2")
        assert len(page["items"]) == 2 and page["total"] >= 2 and page["page"] == 1
    elif n in (10, 11):
        admin = User(True)
        admin.call(ADM + "/" + u.id, "PATCH", dict(is_active=False))
        u.call(ME, status=401)
        request(LOGIN, "POST", u.data, status=403)
        if n == 11:
            admin.call(ADM + "/" + u.id, "PATCH", dict(is_active=True))
            request(LOGIN, "POST", u.data)


def expired():
    u = User()
    time.sleep(902)
    u.call(ME, status=401, code="token_expired")


def run(group, number, test):
    name = f"{group}-{number:02}"
    try:
        test(number)
        result = "PASS"
    except Exception as exc:
        import traceback

        result = f"FAIL {type(exc).__name__} line {traceback.extract_tb(exc.__traceback__)[-1].lineno}: {exc}"
    Path("target/section12").mkdir(parents=True, exist_ok=True)
    Path("target/section12", name).write_text(result, encoding="utf8")
    print(name, result, flush=True)
    return result == "PASS"


class Project:
    def __init__(self):
        self.owner = User()
        self.id = str(uuid.UUID(self.owner.create(PR, name="Alpha")["id"]))
        self.path = PR + "/" + self.id
        self.members = self.path + "/members"
        self.tasks = self.path + "/tasks"

    def add(self, role="member"):
        user = User()
        self.owner.create(self.members, email=user.data["email"], role=role)
        return user

    def task(self, creator=None, **kw):
        return (creator or self.owner).create(self.tasks, title="Original", **kw)

    def archive(self):
        assert self.owner.call(self.path + "/archive", "POST")["is_archived"]


def projects(n):
    project = Project()
    u, p, m = project.owner, project.path, project.members
    if n == 1:
        row = u.call(p)
        assert row["owner_id"] == u.id and not row["is_archived"]
        assert [(a["user_id"], a["role"]) for a in u.call(m)] == [(u.id, "owner")]
    elif n == 2:
        for name in ("ab", "a" * 101):
            u.call(PR, "POST", dict(name=name), 422)
    elif n == 3:
        u.call(PR, "POST", dict(name="Test", description="x" * 2001), 422)
    elif n == 4:
        other = Project()
        other.owner.create(PR, name="Private")
        other.owner.create(other.members, email=u.data["email"], role="viewer")
        assert {r["id"] for r in u.call(PR)["items"]} == {project.id, other.id}
    elif n == 5:
        User().call(p, status=404)
    elif n == 6:
        for i in range(24):
            u.create(PR, name=f"Demo {i}")
        page = u.call(PR + "?page=3&page_size=10")
        assert (len(page["items"]), page["total"], page["page"]) == (5, 25, 3)
    elif n == 7:
        u.call(PR + "?page_size=101", status=(400, 422))
    elif n == 8:
        u.create(PR, name="Beta")
        u.create(PR, name="My ALPHA")
        assert {r["name"] for r in u.call(PR + "?q=alpha")["items"]} == {"Alpha", "My ALPHA"}
    elif n == 9:
        update = dict(name="Updated", description="New")
        assert update.items() <= u.call(p, "PATCH", update).items()
    elif n == 10:
        for role in ("member", "viewer"):
            project.add(role).call(p, "PATCH", dict(name="Denied"), 403)
    elif n in (11, 12):
        project.archive()
        assert u.call(p)["is_archived"]
        if n == 12:
            for path, method, body in [
                (project.tasks, "POST", dict(title="Test")),
                (p, "PATCH", dict(name="Test")),
                (m, "POST", dict(email=account()["email"], role="member")),
            ]:
                u.call(path, method, body, 409, "project_archived")
    elif n == 13:
        tid = str(uuid.UUID(project.task()["id"]))
        cid = str(uuid.UUID(u.create("/tasks/" + tid + "/comments", body="Test")["id"]))
        u.call(p, "DELETE", status=204)
        u.call(p, status=404)
        assert (
            sql(
                f"select (select count(*) from tasks where id='{tid}')+(select count(*) from comments where id='{cid}')"
            )
            == "0"
        )
    elif n == 14:
        project.add().call(p, "DELETE", status=403)
    elif n == 15:
        u.call(PR + "/" + str(uuid.uuid4()), status=404)
    elif n == 16:
        u.call(PR + "/abc", status=(400, 422))


def members(n):
    p = Project()
    u, m = p.owner, p.members
    if n == 2:
        u.call(m, "POST", dict(email=account()["email"], role="member"), 404)
    elif n == 4:
        u.call(m, "POST", dict(email=account()["email"], role="superuser"), 422)
    elif n in (7, 8):
        u.call(
            m + "/" + u.id,
            "PATCH" if n == 7 else "DELETE",
            dict(role="member") if n == 7 else None,
            409,
            "last_owner",
        )
    else:
        v = p.add("viewer" if n == 11 else "member")
        path = m + "/" + v.id
        if n == 1:
            assert p.id in [r["id"] for r in v.call(PR)["items"]]
        elif n == 3:
            u.call(m, "POST", dict(email=v.data["email"], role="member"), 409)
        elif n == 5:
            v.call(m, "POST", dict(email=User().data["email"], role="member"), 403)
        elif n == 6:
            u.call(path, "PATCH", dict(role="viewer"))
            v.call(p.tasks, "POST", dict(title="Test"), 403)
        elif n == 9:
            u.call(path, "PATCH", dict(role="owner"))
            u.call(m + "/" + u.id, "PATCH", dict(role="member"))
            assert v.call(p.path)["owner_id"] == v.id
        elif n in (10, 12):
            if n == 12:
                t = p.task(assignee_id=v.id)
            u.call(path, "DELETE", status=204)
            v.call(p.path, status=404)
            if n == 12:
                assert u.call("/tasks/" + t["id"])["assignee_id"] is None
        elif n == 11:
            assert len(v.call(m)) == 2


def tasks(n):
    p = Project()
    u = p.owner
    if n == 1:
        v = p.add()
        assert (
            dict(
                status="todo", priority="medium", version=1, creator_id=v.id, assignee_id=None
            ).items()
            <= p.task(v).items()
        )
    elif n in (2, 3):
        v = p.add("viewer") if n == 2 else User()
        v.call(p.tasks, "POST", dict(title="Test"), 403 if n == 2 else 404)
    elif n in (4, 5, 6, 8):
        bad = {
            4: [dict(title=""), dict(title="a" * 201)],
            5: [dict(priority="urgent"), dict(status="finished")],
            8: [dict(due_date="01.12.2026")],
        }
        for change in [dict(assignee_id=User().id)] if n == 6 else bad[n]:
            u.call(p.tasks, "POST", {"title": "Test", **change}, 422)
    elif n == 7:
        v = p.add()
        assert p.task(assignee_id=v.id)["assignee_id"] == v.id
    else:
        row = p.task(assignee_id=u.id)
        t = "/tasks/" + row["id"]

        def patch(version=1, expected=200, code=None, **changes):
            return u.call(t, "PATCH", dict(version=version, **changes), expected, code)

        if n == 9:
            p.add().call(t)
        elif n == 10:
            User().call(t, status=404)
        elif n == 11:
            updated = patch(title="Updated")
            assert (
                updated["version"] == 2
                and updated["title"] == "Updated"
                and updated["updated_at"] != row["updated_at"]
            )
        elif n == 12:
            u.call(t, "PATCH", dict(title="No version"), 422)
        elif n == 13:
            good = patch(title="New")
            patch(expected=409, code="version_conflict", title="Old")
            assert u.call(t) == good
        elif n == 14:
            gate = Barrier(2)

            def edit(title):
                gate.wait(timeout=5)
                return request(t, "PATCH", dict(version=1, title=title), u.token, (200, 409))[1]

            with ThreadPoolExecutor(2) as pool:
                assert sorted(pool.map(edit, ["First", "Second"])) == [200, 409]
            assert u.call(t)["version"] == 2
        elif n in (15, 17, 18):
            steps = {
                15: ["in_progress", "done", "in_progress"],
                17: ["cancelled", "todo"],
                18: ["in_progress", "done"],
            }
            for version, state in enumerate(steps[n], 1):
                assert patch(version, status=state)["status"] == state
            if n == 18:
                patch(3, 409, "invalid_status_transition", status="cancelled")
        elif n == 16:
            patch(1, 409, "invalid_status_transition", status="done")
            assert u.call(t)["status"] == "todo"
        elif n == 19:
            assert patch(assignee_id=None)["assignee_id"] is None
        elif n == 20:
            fields = ("project_id", "creator_id", "id")
            patch(expected=(200, 422), **{key: str(uuid.uuid4()) for key in fields})
            current = u.call(t)
            assert all(current[key] == row[key] for key in fields)
        elif n == 21:
            p.add().call(t, "DELETE", status=403)
        elif n == 22:
            v = p.add()
            for actor in (v, u):
                actor.call("/tasks/" + p.task(v)["id"], "DELETE", status=204)
        elif n in (23, 24):
            assert u.call(p.tasks)["total"] == 1
            u.call(t, "DELETE", status=204)
            u.call(t, status=404)
            page = u.call(p.tasks)
            assert page["total"] == 0 and not page["items"]
            if n == 24:
                tid = str(uuid.UUID(row["id"]))
                assert sql(f"select deleted_at is not null from tasks where id='{tid}'") == "t"
        elif n == 25:
            p.archive()
            patch(1, 409, "project_archived", title="Denied")


def group_run(groups):
    jobs = [
        (key, n, fn)
        for key, (size, fn) in groups.items()
        for n in range(1, size + 1)
        if (key, n) != ("AUTH", 13)
    ]
    with ThreadPoolExecutor(4) as pool:
        results = list(pool.map(lambda job: run(*job), jobs))
    return all(results)


def comments(n):
    p = Project()
    u = p.owner
    actor = p.add("viewer" if n == 2 else "member")
    task = "/tasks/" + p.task()["id"]
    path = task + "/comments"
    note = dict(body="Original")
    if n == 2:
        actor.call(path, "POST", note, 403)
    elif n == 3:
        for text in ("", "x" * 2001):
            actor.call(path, "POST", dict(body=text), 422)
    elif n == 4:
        ids = [actor.create(path, body=str(i))["id"] for i in range(25)]
        page = actor.call(path + "?page_size=10")
        assert page["total"] == 25 and [r["id"] for r in page["items"]] == ids[:10]
    elif n == 10:
        u.call(task, "DELETE", status=204)
        actor.call(path, "POST", note, 404)
    elif n == 11:
        p.archive()
        actor.call(path, "POST", note, 409, "project_archived")
    elif n == 12:
        text = "<script>alert(1)</script>"
        row, _, h = request(path, "POST", dict(body=text), actor.token, 201)
        assert row["body"] == text and h["Content-Type"].startswith("application/json")
    else:
        row = actor.create(path, **note)
        assert row["author_id"] == actor.id
        c = "/comments/" + row["id"]
        if n == 5:
            edited = actor.call(c, "PATCH", dict(body="New"))
            assert edited["body"] == "New" and edited["updated_at"] != row["updated_at"]
        elif n in (6, 7):
            (u if n == 7 else p.add()).call(c, "PATCH", note, 403)
        elif n == 8:
            actor.call(c, "DELETE", status=204)
            u.call("/comments/" + actor.create(path, **note)["id"], "DELETE", status=204)
        elif n == 9:
            p.add().call(c, "DELETE", status=403)


def lists(n):
    p = Project()
    v = p.add()
    u = p.owner
    rank = ["critical", "high", "medium", "low"]
    rows = [
        u.create(
            p.tasks,
            title=("Баг" if i % 2 else "Test") + str(i),
            status=["todo", "in_progress", "done"][i % 3],
            priority=rank[i % 4],
            assignee_id=v.id if i % 2 else u.id,
            due_date=f"2026-12-{i + 1:02}",
        )
        for i in range(30)
    ]

    def page(q):
        return u.call(p.tasks + "?" + q)

    def ids(q):
        return [r["id"] for r in page(q)["items"]]

    if n == 1:
        data = u.call(p.tasks)
        assert (data["page"], data["page_size"], data["total"], len(data["items"])) == (
            1,
            20,
            30,
            20,
        )
    elif n in range(2, 7):
        query, predicate = {
            2: ("status=todo", lambda i: i % 3 == 0),
            3: ("status=todo,in_progress", lambda i: i % 3 != 2),
            4: ("priority=high", lambda i: i % 4 == 1),
            5: ("assignee_id=" + v.id, lambda i: i % 2),
            6: ("due_before=2026-12-31&due_after=2026-12-01", lambda i: i > 0),
        }[n]
        assert set(ids(query + "&page_size=100")) == {
            r["id"] for i, r in enumerate(rows) if predicate(i)
        }
    elif n == 7:
        assert ids("q=" + quote("баг")) == ids("q=" + quote("БАГ")) == [r["id"] for r in rows[::-2]]
    elif n == 8:
        assert ids("sort=-created_at") == [r["id"] for r in rows[::-1][:20]]
    elif n == 9:
        expected = sorted(rows, key=lambda r: rank.index(r["priority"]))
        assert ids("sort=-priority,created_at&page_size=100") == [r["id"] for r in expected]
    elif n == 10:
        u.call(p.tasks + "?sort=password", status=(400, 422))
    elif n == 11:
        data = page("status=todo&page_size=5&page=2")
        assert data["total"] == 10 and len(data["items"]) == 5
    elif n == 12:
        data = page("page=999")
        assert data["total"] == 30 and data["items"] == []
    elif n == 13:
        for q in ("page=0", "page_size=-1"):
            u.call(p.tasks + "?" + q, status=(400, 422))
    elif n == 14:
        assert not ids("q=%27%3B+DROP+TABLE+tasks%3B--") and page("page=1")["total"] == 30
    elif n == 15:
        # Count SELECTs on the isolated stack without logging bind values.
        def calls():
            return int(
                sql(
                    "select sum(calls) from pg_stat_statements where query ilike 'select %' "
                    "and query not like '%pg_stat_statements%' and query not ilike 'select 1%'"
                )
            )

        before = calls()
        data = u.call(p.tasks)
        count = calls() - before
        print("SQL statements:", count)
        assert 1 <= count <= 3 and all(r["assignee_name"] for r in data["items"])
    elif n == 16:
        sql(f"""insert into tasks(project_id,creator_id,assignee_id,title)
                select '{p.id}','{u.id}','{v.id}','task '||i from generate_series(31,10000) i""")
        elapsed = []
        for _ in range(200):
            start = time.perf_counter()
            data = u.call(p.tasks)
            elapsed.append((time.perf_counter() - start) * 1000)
            assert data["total"] == 10000 and len(data["items"]) == 20
        p95 = sorted(elapsed)[189]
        print(f"p95: {p95:.2f} ms")
        assert p95 < 300


def errors(n):
    if n == 1:
        request(ME, status=401)
        request(REG, "POST", {}, status=422)
    elif n == 2:
        User().call("/missing", status=404)
    elif n == 3:
        request(LOGIN, "DELETE", status=405)
    elif n == 4:
        request(REG, "POST", b"{", status=400, code="bad_request")
    elif n == 5:
        u = User()
        # Force a database exception on a disposable instance, then restore the table.
        sql("alter table projects rename to projects_err05")
        try:
            err = u.call(PR, status=500, code="internal_error")
            assert err["error"] == dict(code="internal_error", message="internal error", details=[])
        finally:
            sql("alter table projects_err05 rename to projects")


def security(n):
    if n == 1:
        p = Project()
        u = p.owner
        u.call(ME)
        User(True).call(ADM)
        u.call(p.members)
        t = "/tasks/" + p.task()["id"]
        u.call(t)
        u.create(t + "/comments", body="Test")
        u.call(t + "/comments")
        u.call(p.tasks)
    elif n == 2:
        p = Project()
        u = User()
        t = "/tasks/" + p.task()["id"]
        c = "/comments/" + p.owner.create(t + "/comments", body="Test")["id"]
        viewer = p.add("viewer")
        assert viewer.call(c)["body"] == "Test"
        assert viewer.call(p.members + "/" + p.owner.id)["role"] == "owner"
        failures = []
        for path, data in [
            (t, dict(version=1, title="Other")),
            (c, dict(body="Other")),
            (p.members + "/" + p.owner.id, dict(role="viewer")),
        ]:
            for method in ("GET", "PATCH", "DELETE"):
                try:
                    u.call(path, method, data if method == "PATCH" else None, 404)
                except AssertionError as e:
                    failures.append(str(e))
        assert not failures, failures
    elif n == 3:
        request(REG, "POST", b"x" * 1048577, status=413)
    elif n == 4:
        h = request("/health")[2]
        assert h["X-Content-Type-Options"] == "nosniff" and h["X-Frame-Options"] == "DENY"
    elif n == 5:
        assert (
            "Access-Control-Allow-Origin"
            not in request("/health", headers={"Origin": "https://other.invalid"})[2]
        )


def ready():
    for _ in range(60):
        try:
            if request("/health/ready", root=True)[0] == {"status": "ok"}:
                return
        except (OSError, AssertionError):
            pass
        time.sleep(1)
    raise RuntimeError("Readiness timeout")


def ops(n):
    if n == 1:
        assert request("/health", root=True)[0] == {"status": "ok"}
    elif n == 2:
        ready()
        try:
            compose("stop", "db")
            request("/health/ready", status=503, root=True)
            request("/health", root=True)
        finally:
            compose("start", "db")
            ready()
    elif n == 3:
        assert (
            request("/health", headers={"X-Request-ID": "abc-123"}, root=True)[2]["X-Request-ID"]
            == "abc-123"
        )
        assert uuid.UUID(request("/health", root=True)[2]["X-Request-ID"])
    elif n == 4:
        uid = str(uuid.uuid4())
        request("/health", headers={"X-Request-ID": uid}, root=True)
        lines = compose("logs", "--no-log-prefix", "app").splitlines()
        records = [json.loads(line) for line in lines if line.strip()]
        http = [r for r in records if r.get("message") == "HTTP"]
        assert any(r["request_id"] == uid for r in http)
        assert all(
            {"method", "path", "status", "duration_ms", "request_id"} <= r.keys() for r in http
        )
        print(f"JSON logs: {len(records)}, HTTP: {len(http)}")
    elif n == 6:

        def schema():
            # Modern pg_dump inserts a random session guard in its output.
            dump = compose("exec", "-T", "db", "pg_dump", "-U", "taskflow", "-s", "taskflow")
            return [
                line
                for line in dump.splitlines()
                if not line.startswith(("\\restrict", "\\unrestrict"))
            ]

        before = schema()
        compose("restart", "app")
        ready()
        assert schema() == before
        assert sql("select version,success from flyway_schema_history") == "1|t"
    elif n == 7:
        u = User()

        def waiting():
            return sql(
                "select count(*) from pg_stat_activity where wait_event_type='Lock' "
                "and query like 'select count(*) from projects%'"
            )

        with ThreadPoolExecutor(3) as pool:
            lock = pool.submit(
                sql,
                "begin; lock table projects in access exclusive mode; select pg_sleep(8); commit",
            )
            try:
                for _ in range(15):
                    if (
                        sql(
                            "select count(*) from pg_locks where relation='projects'::regclass "
                            "and mode='AccessExclusiveLock' and granted"
                        )
                        == "1"
                    ):
                        break
                pending = pool.submit(u.call, PR)
                for _ in range(15):
                    if waiting() == "1":
                        break
                else:
                    raise RuntimeError("Request did not reach lock")
                stop = pool.submit(compose, "stop", "-t", "30", "app")
                time.sleep(1)
                assert not pending.done() and "Commencing graceful shutdown" in compose(
                    "logs", "--tail", "5", "app"
                )
                assert pending.result()["total"] == 0
                lock.result()
                stop.result()
                assert not compose("ps", "--status", "running", "-q", "app")
            finally:
                if "stop" in locals():
                    stop.result()
                compose("start", "app")
                ready()
    else:
        raise ValueError(n)


def audit(_):
    import re

    assert Path(".env.example").is_file()
    files = (
        subprocess.check_output(
            ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"]
        )
        .decode()
        .split("\0")
    )
    pattern = re.compile(
        rb"-----BEGIN (?:RSA |EC )?PRIVATE KEY-----|"
        rb"(?im:^\s*(?:POSTGRES_PASSWORD|TASKFLOW_JWTKEY|spring\.datasource\.password|taskflow\.jwt-key)\s*[:=]\s*[a-zA-Z0-9+/]{8,})|"
        rb"eyJ[A-Za-z0-9_-]{12,}\.eyJ[A-Za-z0-9_-]{12,}\.[A-Za-z0-9_-]{20,}"
    )
    for name in filter(None, files):
        assert Path(name).name != ".env" and not pattern.search(Path(name).read_bytes()), name
    image = compose("images", "-q", "app")
    env = json.loads(
        subprocess.check_output(
            ["docker", "image", "inspect", image, "--format", "{{json .Config.Env}}"]
        )
    )
    assert all(not re.search("password|secret|jwt", x, re.I) for x in env)
    history = subprocess.check_output(
        ["docker", "history", "--no-trunc", "--format", "{{.CreatedBy}}", image]
    )
    assert not pattern.search(history)
    assert set(compose("exec", "-T", "app", "ls", "-A", "/app").split()) == {"classes", "lib"}
    import io
    import tarfile

    data = subprocess.check_output(
        COMPOSE + ["exec", "-T", "app", "tar", "-C", "/app", "-cf", "-", "classes"]
    )
    with tarfile.open(fileobj=io.BytesIO(data)) as files:
        for item in files:
            if item.isfile():
                assert not item.name.endswith((".key", ".pem", ".env"))
                assert not pattern.search(files.extractfile(item).read()), item.name
    expected = {
        Path(path).name: sha
        for sha, path in (
            line.split() for line in Path("runtime.lock").read_text().splitlines()[1:]
        )
    }
    actual = compose("exec", "-T", "app", "sh", "-c", "sha256sum /app/lib/*.jar")
    assert {
        Path(path).name: sha for sha, path in (line.split() for line in actual.splitlines())
    } == expected


def coverage(_):
    import xml.etree.ElementTree as ET

    target = Path(os.getenv("REPORT_DIR", "target"))
    suites = [ET.parse(p).getroot() for p in (target / "surefire-reports").glob("TEST-*.xml")]
    assert suites and all(
        int(s.get(k)) == 0 for s in suites for k in ("errors", "failures", "skipped")
    )
    report = ET.parse(target / "site/jacoco/jacoco.xml")
    for metric in ("LINE", "INSTRUCTION"):
        row = report.find(f"counter[@type='{metric}']")
        covered = int(row.get("covered"))
        ratio = covered / (covered + int(row.get("missed")))
        print(f"{metric}: {ratio:.2%}")
        assert ratio >= 0.8


def startup():
    # A new project prevents an existing database or application from satisfying the probe.
    project = "taskflow129boot" + uuid.uuid4().hex[:10]
    env = dict(os.environ, APP_PORT="18094")
    cmd = ["docker", "compose", "-p", project]
    cached = any(
        int(count)
        for count in subprocess.check_output(
            ["docker", "system", "df", "--format", "{{.TotalCount}}"], text=True
        ).splitlines()
    )
    output = Path("target/section12/NFR-05")
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text("FAIL startup did not complete", encoding="utf8")
    start = time.monotonic()
    try:
        subprocess.run(cmd + ["up", "-d", "--build"], env=env, check=True)
        while time.monotonic() - start < 300:
            conn = HTTPConnection("127.0.0.1", 18094, timeout=2)
            try:
                conn.request("GET", "/health")
                response = conn.getresponse()
                if response.status == 200 and json.loads(response.read()) == {"status": "ok"}:
                    elapsed = time.monotonic() - start
                    result = "PASS" if elapsed <= 60 else f"FAIL startup {elapsed:.2f} s"
                    if cached and elapsed <= 60:
                        result = f"PARTIAL {elapsed:.2f} s, base images cached"
                    output.write_text(result, encoding="utf8")
                    print(f"NFR-05: {elapsed:.2f} s, cached images: {cached}")
                    return result == "PASS"
            except OSError:
                pass
            finally:
                conn.close()
            time.sleep(0.25)
        raise RuntimeError("No health response within five minutes")
    finally:
        subprocess.run(cmd + ["down", "--volumes", "--rmi", "local"], env=env, check=True)


def report():
    import xml.etree.ElementTree as ET

    counts = dict(AUTH=18, USR=11, PRJ=16, MEM=12, TSK=25, LST=16, CMT=12, ERR=5, SEC=6, NFR=8)
    extra = {"AUTH-15", "AUTH-18", "USR-06", "MEM-12", "TSK-14", "LST-15", "LST-16", "NFR-07"}
    suite = ET.Element("testsuite", name="TaskFlow section 12", tests=str(sum(counts.values())))
    failures = skipped = 0
    for group, size in counts.items():
        for i in range(1, size + 1):
            name = f"{group}-{i:02}"
            case = ET.SubElement(
                suite, "testcase", classname=group, name=name + ("*" if name in extra else "")
            )
            path = Path("target/section12", name)
            result = path.read_text(encoding="utf8").strip() if path.exists() else "MISSING"
            if result.startswith("PARTIAL") or result == "MISSING":
                ET.SubElement(case, "skipped", message=result)
                skipped += 1
            elif result != "PASS":
                ET.SubElement(case, "failure", message=result)
                failures += 1
    suite.set("failures", str(failures))
    suite.set("skipped", str(skipped))
    ET.indent(suite)
    ET.ElementTree(suite).write("target/section12.xml", encoding="utf-8", xml_declaration=True)
    print(f"{len(suite) - failures - skipped} passed, {failures} failed, {skipped} incomplete")
    return not failures and not skipped


def main():
    if sys.argv[1:] == ["startup"]:
        return startup()
    if sys.argv[1:] == ["report"]:
        return report()
    if len(sys.argv) != 2 or sys.argv[1] not in ("expiry", "core", "more", "ops", "audit", "load"):
        raise SystemExit("Choose startup, expiry, core, more, ops, audit, load or report")
    mode = sys.argv[1]
    ready()
    if mode == "expiry":
        return run("AUTH", 13, lambda _: expired())
    if mode == "core":
        return group_run(
            {
                "AUTH": (18, auth),
                "USR": (11, users),
                "PRJ": (16, projects),
                "MEM": (12, members),
                "TSK": (25, tasks),
            }
        )
    if mode == "more":
        ok = group_run(
            {"LST": (14, lists), "CMT": (12, comments), "ERR": (4, errors), "SEC": (5, security)}
        )
        return run("ERR", 5, errors) and ok
    if mode == "ops":
        return all([run("NFR", i, ops) for i in [1, 2, 3, 4, 6, 7]])
    if mode == "audit":
        return all([run("SEC", 6, audit), run("NFR", 8, coverage)])
    if "pg_stat_statements" not in sql("show shared_preload_libraries"):
        raise RuntimeError("Start disposable PostgreSQL with pg_stat_statements")
    sql("create extension if not exists pg_stat_statements")
    return all([run("LST", i, lists) for i in (15, 16)])


if __name__ == "__main__":
    sys.exit(not main())
