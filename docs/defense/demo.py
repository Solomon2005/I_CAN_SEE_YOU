"""Run a local TaskFlow walkthrough with curl. Never print account credentials."""

import argparse
import json
import secrets
import subprocess
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--auto", action="store_true", help="Run without pauses")
    args = parser.parse_args()
    base = f"http://127.0.0.1:{args.port}/api/v1"

    def stage(title):
        print(f"\n{title}")
        if not args.auto:
            input("Нажмите Enter для продолжения ")

    def call(method, path, status=200, token=None, data=None, code=None):
        # Pass credentials through stdin so they stay out of terminal history and process arguments.
        config = ['header = "Content-Type: application/json"']
        if token:
            config.append(f'header = "Authorization: Bearer {token}"')
        if data is not None:
            config.append(
                "data = " + json.dumps(json.dumps(data, ensure_ascii=False), ensure_ascii=False)
            )
        result = subprocess.run(
            [
                "curl",
                "-q",
                "--silent",
                "--show-error",
                "--noproxy",
                "*",
                "--max-time",
                "12",
                "--config",
                "-",
                "--request",
                method,
                "--write-out",
                "\\n%{http_code}",
                base + path,
            ],
            input="\n".join(config) + "\n",
            encoding="utf-8",
            stdout=subprocess.PIPE,
            check=True,
        )
        body, actual = result.stdout.rsplit("\n", 1)
        obj = json.loads(body or "{}")
        error = obj.get("error", {}).get("code")
        print(f"{method:6} {path}  →  {actual} {error or ''}")
        if int(actual) != status or (code and error != code):
            raise RuntimeError(f"Ожидался HTTP {status} {code or ''}")
        return obj

    def account(name):
        credentials = dict(
            email=f"demo_{uuid.uuid4().hex}@test.local", password=secrets.token_hex(18) + "a1"
        )
        profile = call("POST", "/auth/register", 201, data=dict(credentials, full_name=name))
        session = call("POST", "/auth/login", data=credentials)
        return profile, session

    def logout(session):
        call(
            "POST",
            "/auth/logout",
            204,
            session["access_token"],
            {"refresh_token": session["refresh_token"]},
        )

    stage("1. Готовность сервера и вход двух пользователей")
    call("GET", "/health/ready")
    _, first = account("Ирина")
    owner = first["access_token"]
    try:
        user, second = account("Михаил")
        member = second["access_token"]
        try:
            project = call("POST", "/projects", 201, owner, {"name": "Выпуск версии 1.0"})
            p = "/projects/" + project["id"]
            try:
                stage("2. Михаил вне проекта, затем получает роль viewer")
                call("GET", p, 404, member, code="not_found")
                call("POST", p + "/members", 201, owner, dict(email=user["email"], role="viewer"))
                call("GET", p, token=member)
                body = dict(title="Проверить сборку", assignee_id=user["id"])
                call("POST", p + "/tasks", 403, member, body, "forbidden")
                stage("3. Ирина меняет роль Михаила на member. Он создаёт задачу")
                call("PATCH", p + "/members/" + user["id"], 200, owner, {"role": "member"})
                task = call("POST", p + "/tasks", 201, member, body)
                path = "/tasks/" + task["id"]
                print("Первая версия", task["version"], task["title"], task["status"])
                stage("4. Два клиента изменяют одну версию. Вторая запись отклоняется")
                old = call("GET", path, token=owner)
                changed = call(
                    "PATCH", path, 200, member, dict(version=task["version"], status="in_progress")
                )
                print("Сохранена версия", changed["version"], changed["status"])
                call(
                    "PATCH",
                    path,
                    409,
                    owner,
                    dict(version=old["version"], title="Старые данные"),
                    "version_conflict",
                )
                current = call("GET", path, token=owner)
                if (current["version"], current["title"], current["status"]) != (
                    2,
                    body["title"],
                    "in_progress",
                ):
                    raise RuntimeError("Нарушена целостность задачи")
                print("После конфликта", current["version"], current["title"], current["status"])
                stage("5. Обсуждение и завершение задачи")
                call("POST", path + "/comments", 201, member, {"body": "Проверки прошли"})
                call("PATCH", path, 200, owner, dict(version=current["version"], status="done"))
                page = call("GET", p + "/tasks?status=done", token=owner)
                if page["total"] != 1 or page["items"][0]["id"] != task["id"]:
                    raise RuntimeError("Задача не найдена")
                print("Завершено задач", page["total"])
            finally:
                call("DELETE", p, 204, owner)
        finally:
            logout(second)
    finally:
        logout(first)
    print("Демонстрация завершена. Проект удалён, два тестовых аккаунта остались в локальной БД.")


if __name__ == "__main__":
    main()
