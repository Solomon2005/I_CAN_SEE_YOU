"""Role checks for the local taskflow-check Compose stack with default settings."""

import secrets
import subprocess
import uuid

import smoke


def sql(statement):
    return subprocess.check_output(
        [
            "docker",
            "compose",
            "-p",
            "taskflow-check",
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
            statement,
        ],
        text=True,
    ).strip()


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def main():
    if smoke.BASE != "http://127.0.0.1:8000/api/v1":
        raise RuntimeError("Set BASE_URL=http://127.0.0.1:8000/api/v1 for taskflow-check")
    run = uuid.uuid4().hex
    roles = ("owner", "member", "viewer", "outside", "admin")
    emails = {r: f"{r}_{run}@test.local" for r in roles}
    addresses = ",".join(f"'{email}'" for email in emails.values())
    users = f"select id from users where email in ({addresses})"
    ids, accounts, tokens, refresh = {}, {}, {}, {}
    count = 0

    def api(role, method, path, status=200, body=None):
        nonlocal count
        try:
            result = smoke.call(method, path, status, body, tokens[role] if role else None)
        except AssertionError as exc:
            raise AssertionError(f"{role or 'anonymous'}: {exc}") from exc
        count += 1
        return result

    try:
        for role, email in emails.items():
            accounts[role] = dict(email=email, password=secrets.token_hex(16) + "a1")
            profile = api(None, "POST", "/auth/register", 201, dict(accounts[role], full_name=role))
            check(profile["role"] == "user", "Unexpected global role")
            ids[role] = str(uuid.UUID(profile["id"]))
        check(
            sql(
                f"update users set role='admin' where email='{emails['admin']}' "
                f"and id='{ids['admin']}' returning id"
            )
            == ids["admin"],
            "Wrong database",
        )
        for role in roles:
            pair = api(None, "POST", "/auth/login", 200, accounts[role])
            tokens[role] = pair["access_token"]
            refresh[role] = {"refresh_token": pair["refresh_token"]}
            me = api(role, "GET", "/users/me")
            check(me["id"] == ids[role] and "password_hash" not in me, "Invalid profile")

        admin = "/admin/users"
        target = admin + "/" + ids["outside"]
        for role in roles[:-1]:
            api(role, "GET", admin, 403)
            api(role, "PATCH", target, 403, {"is_active": False})
        page = api("admin", "GET", admin + "?page_size=2")
        check(
            len(page["items"]) == 2 and all("password_hash" not in row for row in page["items"]),
            "Unexpected admin response",
        )
        api("admin", "GET", admin + "?page_size=101", 422)
        name = api("outside", "PATCH", "/users/me", 200, {"full_name": "Updated"})
        check(name["full_name"] == "Updated", "Profile change failed")

        project = api("owner", "POST", "/projects", 201, {"name": "Roles"})
        p = "/projects/" + project["id"]
        m, tasks = p + "/members", p + "/tasks"
        member, owner = m + "/" + ids["member"], m + "/" + ids["owner"]
        for role in ("member", "viewer"):
            invite = {"email": emails[role], "role": role}
            api("owner", "POST", m, 201, invite)
            api("owner", "POST", m, 409, invite)
        api("owner", "PATCH", p, 200, {"name": "Renamed"})
        api("owner", "DELETE", owner, 409)
        api("owner", "PATCH", owner, 409, {"role": "viewer"})
        task = api("owner", "POST", tasks, 201, {"title": "Shared", "assignee_id": ids["member"]})
        t = "/tasks/" + task["id"]
        comments = t + "/comments"
        note = {"body": "Hello"}
        c = "/comments/" + api("member", "POST", comments, 201, note)["id"]
        for role in (*roles, None):
            expected = 401 if not role else 404 if role in ("outside", "admin") else 200
            for path in (p, m, tasks, t, comments):
                api(role, "GET", path, expected)
            if role:
                listing = api(role, "GET", "/projects?q=renamed&archived=false")
                check(listing["total"] == int(expected == 200), f"Project visibility: {role}")
            if role == "owner":
                continue
            denied = 403 if expected == 200 else expected
            for method, path, body in [
                ("PATCH", p, {"name": "Forbidden"}),
                ("POST", p + "/archive", None),
                ("POST", m, {"email": emails["outside"], "role": "member"}),
                ("PATCH", member, {"role": "owner"}),
                ("DELETE", member, None),
                ("DELETE", p, None),
                ("DELETE", t, None),
            ]:
                api(role, method, path, denied, body)
            if role != "member":
                api(role, "POST", tasks, denied, {"title": "Denied"})
                api(role, "PATCH", t, denied, {"version": 1, "title": "Denied"})
                api(role, "POST", comments, denied, note)
                api(role, "PATCH", c, denied, note)
                api(role, "DELETE", c, denied)

        api("member", "PATCH", t, 200, {"version": 1, "priority": "high"})
        own = api("member", "POST", tasks, 201, {"title": "Mine"})
        api("member", "DELETE", "/tasks/" + own["id"], 204)
        api("owner", "PATCH", c, 403, note)
        api("member", "PATCH", c, 200, {"body": "Edited"})
        check(api("viewer", "GET", comments)["items"][0]["body"] == "Edited", "Comment edit")
        api("owner", "DELETE", c, 204)
        other = "/comments/" + api("owner", "POST", comments, 201, note)["id"]
        api("member", "PATCH", other, 403, note)
        api("member", "DELETE", other, 403)
        api("owner", "DELETE", other, 204)
        mine = "/comments/" + api("member", "POST", comments, 201, note)["id"]
        api("member", "DELETE", mine, 204)
        check(api("viewer", "GET", comments)["total"] == 0, "Comment deletion")
        api("member", "GET", comments + "?page=0", 422)
        api("owner", "DELETE", member, 204)
        api("member", "GET", t, 404)
        updated = api("owner", "GET", t)
        check(updated["assignee_id"] is None and updated["version"] == 3, "Assignment cleanup")
        viewer = m + "/" + ids["viewer"]
        api("owner", "PATCH", viewer, 200, {"role": "owner"})
        api("viewer", "PATCH", owner, 200, {"role": "member"})
        check(api("owner", "GET", p)["owner_id"] == ids["viewer"], "Owner transfer")
        api("owner", "POST", p + "/archive", 403)
        api("viewer", "POST", p + "/archive")
        check(api("owner", "GET", p)["is_archived"], "Archive flag")
        api("viewer", "PATCH", p, 409, {"name": "Locked"})
        api("owner", "POST", comments, 409, note)
        api("viewer", "DELETE", t, 409)
        api("viewer", "DELETE", p, 409)

        api("admin", "PATCH", target, 200, {"is_active": False})
        api("outside", "GET", "/users/me", 401)
        api(None, "POST", "/auth/login", 403, accounts["outside"])
        api("admin", "PATCH", target, 200, {"is_active": True})
        api(None, "POST", "/auth/refresh", 401, refresh["outside"])
        api(None, "POST", "/auth/login", 200, accounts["outside"])
        new = secrets.token_hex(16) + "a1"
        api(
            "member",
            "PATCH",
            "/users/me",
            200,
            {"current_password": accounts["member"]["password"], "new_password": new},
        )
        api(None, "POST", "/auth/refresh", 401, refresh["member"])
        api(None, "POST", "/auth/login", 401, accounts["member"])
        api(None, "POST", "/auth/login", 200, dict(accounts["member"], password=new))
        pair = api(None, "POST", "/auth/refresh", 200, refresh["owner"])
        rotated = {"refresh_token": pair["refresh_token"]}
        api(None, "POST", "/auth/refresh", 401, refresh["owner"])
        api(None, "POST", "/auth/refresh", 401, rotated)
        api("admin", "POST", "/auth/logout", 204, refresh["admin"])
        api(None, "POST", "/auth/refresh", 401, refresh["admin"])
    finally:
        sql(
            f"begin; delete from projects where owner_id in ({users}); "
            f"delete from users where email in ({addresses}); commit;"
        )
    print(f"TaskFlow roles OK: {count} requests")


if __name__ == "__main__":
    main()
