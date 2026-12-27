"""Проверка API на локальном экземпляре TaskFlow."""

import json
import os
import secrets
import uuid
from urllib.error import HTTPError
from urllib.request import Request, urlopen

BASE = os.getenv("BASE_URL", "http://localhost:8000/api/v1").rstrip("/")


def call(method, path, status=200, data=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps(data).encode() if data is not None else None
    req = Request(BASE + path, body, headers, method=method)
    try:
        response = urlopen(req, timeout=10)
    except HTTPError as exc:
        response = exc
    with response:
        if response.status != status:
            raise AssertionError(f"{method} {path}: {response.status}, expected {status}")
        return json.loads(response.read() or b"{}")


def main():
    call("GET", "/health/ready")
    account = {
        "email": f"user_{uuid.uuid4()}@test.local",
        "password": secrets.token_hex(18) + "a1",
        "full_name": "Smoke",
    }
    call("POST", "/auth/register", 201, account)
    pair = call("POST", "/auth/login", data=account)
    token = pair["access_token"]
    project = call("POST", "/projects", 201, {"name": "Smoke"}, token)
    path = "/projects/" + project["id"]
    try:
        task = call("POST", path + "/tasks", 201, {"title": "Check"}, token)
        item = "/tasks/" + task["id"]
        update = {"version": task["version"], "status": "in_progress"}
        changed = call("PATCH", item, 200, update, token)
        if changed["version"] != task["version"] + 1 or changed["status"] != "in_progress":
            raise AssertionError("Task update was not applied")
        conflict = call("PATCH", item, 409, update, token)
        if conflict["error"]["code"] != "version_conflict":
            raise AssertionError("Unexpected conflict")
        query = path + "/tasks?status=in_progress&q=check&sort=-priority,created_at"
        results = call("GET", query, token=token)
        if results["total"] != 1 or [row["id"] for row in results["items"]] != [task["id"]]:
            raise AssertionError("Updated task missing from filtered list")
        if call("GET", path + "/tasks?status=todo", token=token)["total"] != 0:
            raise AssertionError("Task still listed as todo")
        call("POST", item + "/comments", 201, {"body": "Hello"}, token)
        call("DELETE", item, 204, token=token)
        call("GET", item, 404, token=token)
        results = call("GET", path + "/tasks", token=token)
        if results["total"] != 0 or results["items"]:
            raise AssertionError("Deleted task still listed")
    finally:
        call("DELETE", path, 204, token=token)
    call("POST", "/auth/logout", 204, {"refresh_token": pair["refresh_token"]}, token)
    print("TaskFlow smoke OK")


if __name__ == "__main__":
    main()
