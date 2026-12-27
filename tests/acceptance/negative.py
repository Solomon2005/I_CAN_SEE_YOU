"""Negative API contract checks for the local taskflow-check stack."""

import json
import secrets
import uuid
from http.client import HTTPConnection

import smoke
from roles import check, sql


def main():
    check(smoke.BASE == "http://127.0.0.1:8000/api/v1", "Use local taskflow-check")
    email = f"validation_{uuid.uuid4().hex}@test.local"
    account = dict(email=email, password=secrets.token_hex(16) + "a1", full_name="Validation")
    uid = str(uuid.UUID(smoke.call("POST", "/auth/register", 201, account)["id"]))
    missing = str(uuid.uuid4())
    failures = []
    count = 0

    def reject(method, path, status, data=None, code=None, media="application/json", auth=True):
        nonlocal count
        count += 1
        headers = {"Content-Type": media, "X-Request-ID": f"validation-{count}"}
        if auth:
            headers["Authorization"] = "Bearer " + token
        body = (
            data
            if isinstance(data, bytes)
            else json.dumps(data).encode()
            if data is not None
            else None
        )
        conn = HTTPConnection("127.0.0.1", 8000, timeout=10)
        try:
            url = path if path.startswith(("/health", "/api/v1/")) else "/api/v1" + path
            conn.request(method, url, body, headers)
            response = conn.getresponse()
            raw = response.read()
            error = {}
            try:
                error = json.loads(raw)["error"]
                check(
                    response.status == status
                    and error["code"]
                    == (
                        code
                        or {
                            400: "bad_request",
                            401: "unauthorized",
                            404: "not_found",
                            405: "method_not_allowed",
                            413: "payload_too_large",
                            415: "unsupported_media_type",
                            422: "validation_error",
                            429: "rate_limited",
                        }[status]
                    ),
                    "status/code",
                )
                check(error["message"] and isinstance(error["details"], list), "error format")
                check(response.getheader("X-Request-ID") == headers["X-Request-ID"], "request id")
                if status == 422:
                    check(
                        all(d["field"] and d["issue"] for d in error["details"])
                        and error["details"],
                        "fields",
                    )
                if status == 429:
                    check(int(response.getheader("Retry-After")) > 0, "retry delay")
            except (AssertionError, KeyError, ValueError, TypeError) as exc:
                failures.append(
                    f"#{count} {method} {path}: expected {status}, got {response.status} {error.get('code')} ({exc})"
                )
        finally:
            conn.close()

    try:
        check(
            sql(f"update users set role='admin' where id='{uid}' and email='{email}' returning id")
            == uid,
            "Wrong database",
        )
        token = smoke.call("POST", "/auth/login", data=account)["access_token"]
        p = "/projects/" + smoke.call("POST", "/projects", 201, {"name": "Validation"}, token)["id"]
        m, tasks = p + "/members", p + "/tasks"
        member = m + "/" + uid
        t = "/tasks/" + smoke.call("POST", tasks, 201, {"title": "Original"}, token)["id"]
        notes = t + "/comments"
        c = "/comments/" + smoke.call("POST", notes, 201, {"body": "Original"}, token)["id"]
        admin, me = "/admin/users", "/users/me"
        register, login = "/auth/register", "/auth/login"
        for path in ("/health", "/health/ready", "/api/v1/health", "/api/v1/health/ready"):
            reject("POST", path, 405, auth=False)
        reject("GET", "/unknown", 404)
        for path in (
            register,
            login,
            "/auth/refresh",
            "/auth/logout",
            "/projects",
            m,
            tasks,
            notes,
        ):
            reject("POST", path, 422 if path == register else 400)
            reject("POST", path, 400, b"{")
            reject("POST", path, 422, {})
            reject("POST", path, 415, b"{}", media="text/plain")
        for path in (me, admin + "/" + uid, p, member, t, c):
            reject("PATCH", path, 400)
            reject("PATCH", path, 400, b"{")
            reject("PATCH", path, 415, b"{}", media="text/plain")
        reject("POST", register, 413, b"x" * (1024 * 1024 + 1))
        reject("POST", register, 409, account, "email_taken")
        for change in (
            dict(email="bad"),
            dict(password="short"),
            dict(password="A1" + "я" * 36),
            dict(full_name=" "),
            dict(full_name="x" * 101),
        ):
            reject("POST", register, 422, dict(account, **change))
        reject("POST", "/auth/refresh", 401, {"refresh_token": "invalid"})
        reject("POST", "/auth/logout", 401, {"refresh_token": "invalid"}, auth=False)
        for i in range(5):
            reject(
                "POST",
                login,
                401 if i < 4 else 429,
                dict(account, password="wrong"),
                "invalid_credentials" if i < 4 else "rate_limited",
            )
        for path in (me, admin, "/projects", p, m, tasks, t, notes):
            reject("GET", path, 401, auth=False)
        for path in (admin + "/" + uid, me, p, member, t, c):
            reject("PATCH", path, 401, {}, auth=False)
        for path in ("/projects", p + "/archive", m, tasks, notes):
            reject("POST", path, 401, {}, auth=False)
        for path in (p, member, t, c):
            reject("DELETE", path, 401, auth=False)
        for body in (
            {"full_name": " "},
            {"new_password": "weak"},
            {"new_password": "Newpass123"},
            {"current_password": "wrong", "new_password": "Newpass123"},
        ):
            reject("PATCH", me, 422, body)
        reject("PATCH", admin + "/" + uid, 422, {})
        reject("PATCH", admin + "/" + missing, 404, {"is_active": False})
        reject("GET", admin + "?page=bad", 400)
        for path in (admin, "/projects", tasks, notes):
            for query in ("page=0", "page_size=101"):
                reject("GET", path + "?" + query, 422)
        reject("GET", "/projects?archived=no", 422)
        for path in ("/projects/", "/tasks/"):
            reject("GET", path + "bad", 400)
            reject("GET", path + missing, 404)
        for path in ("/projects/", "/tasks/", "/comments/", m + "/"):
            reject("DELETE", path + missing, 404)
            reject("DELETE", path + "bad", 400)
        reject("POST", "/projects/" + missing + "/archive", 404)
        reject("GET", "/projects/" + missing + "/members", 404)
        reject("PATCH", "/projects/" + missing, 404, {"name": "Missing"})
        reject("PATCH", m + "/" + missing, 404, {"role": "viewer"})
        reject("PATCH", "/tasks/" + missing, 404, {"version": 1})
        reject("PATCH", "/comments/" + missing, 404, {"body": "Missing"})
        reject("GET", "/tasks/" + missing + "/comments", 404)
        reject("GET", "/projects/" + missing + "/tasks", 404)
        reject("POST", "/projects", 422, {"name": "ab"})
        reject("PATCH", p, 422, {"description": "x" * 2001})
        reject("POST", m, 422, {"email": email, "role": "admin"})
        reject("POST", m, 409, {"email": email, "role": "owner"}, "already_member")
        reject("PATCH", member, 422, {"role": "unknown"})
        reject("DELETE", member, 409, code="last_owner")
        for query in (
            "status=todo,",
            "priority=extreme",
            "sort=-unknown",
            "due_before=bad",
            "due_after=2025-02-29",
            "assignee_id=bad",
        ):
            reject("GET", tasks + "?" + query, 422)
        for change in (
            dict(title=" "),
            dict(title="x" * 201),
            dict(status="bad"),
            dict(priority=None),
            dict(description=[]),
            dict(assignee_id=missing),
            dict(due_date="bad"),
        ):
            reject("POST", tasks, 422, dict({"title": "Valid"}, **change))
            reject("PATCH", t, 422, dict(version=1, **change))
        reject("PATCH", t, 422, {"version": "1"})
        reject("PATCH", t, 409, {"version": 2}, "version_conflict")
        reject("PATCH", t, 409, {"version": 1, "status": "done"}, "invalid_status_transition")
        for body in (" ", "x" * 2001):
            reject("POST", notes, 422, {"body": body})
            reject("PATCH", c, 422, {"body": body})
        check(smoke.call("GET", t, token=token)["version"] == 1, "Task changed")
        check(
            smoke.call("GET", notes, token=token)["items"][0]["body"] == "Original",
            "Comment changed",
        )
    finally:
        sql(
            f"begin; delete from projects where owner_id='{uid}'; "
            f"delete from users where id='{uid}' and email='{email}'; commit;"
        )
    if failures:
        raise AssertionError(f"{len(failures)}/{count} failures\n" + "\n".join(failures))
    print(f"TaskFlow negative OK: {count} requests")


if __name__ == "__main__":
    main()
