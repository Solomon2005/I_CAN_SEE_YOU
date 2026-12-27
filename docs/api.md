# Справочник HTTP API

Базовый адрес по умолчанию — `http://127.0.0.1:8000/api/v1`. Тела запросов передаются как `application/json`. Для закрытых маршрутов нужен `Authorization: Bearer <access_token>`. В таблицах `{p}`, `{u}`, `{t}`, `{c}` обозначают UUID проекта, пользователя, задачи и комментария. [Swagger UI](http://127.0.0.1:8000/docs) и [OpenAPI JSON](http://127.0.0.1:8000/v3/api-docs) доступны после запуска.

## Сессии и профиль

| Метод и путь | Входные данные и результат |
|---|---|
| POST /auth/register | Публичный. email, password и full_name. 201, роль user |
| POST /auth/login | Публичный. email и password. 200, access_token на 15 минут и refresh_token на 7 дней |
| POST /auth/refresh | Публичный. refresh_token. 200, сохраните новую пару целиком |
| POST /auth/logout | Текущий refresh_token и авторизация. 204 |
| GET /users/me | 200, профиль текущего пользователя |
| PATCH /users/me | full_name или current_password и new_password. 200 |
| GET /admin/users | Только admin. 200, страница пользователей |
| PATCH /admin/users/{u} | Только admin. Например, `{"is_active":false}`. 200 |

После пяти попыток входа для пары IP и email за минуту шестой запрос получает 429. Пауза указана в заголовке `Retry-After`. При смене пароля старые refresh-токены отзываются. Повторный обмен уже использованного токена отзывает цепочку.

## Проекты и участники

| Путь | Методы |
|---|---|
| /projects | POST с name (3–100 символов) и необязательным description до 2 000 символов → 201. GET с q и archived → 200 |
| /projects/{p} | GET → 200. Владелец может изменить name или description через PATCH → 200, удалить через DELETE → 204 |
| /projects/{p}/archive | POST владельца без тела → 200. После этого проект доступен только для чтения |
| /projects/{p}/members | GET → 200, массив участников. POST владельца с email и role → 201 |
| /projects/{p}/members/{u} | GET → 200. PATCH владельца с role → 200. DELETE владельца → 204 |

Допустимые роли — `owner`, `member`, `viewer`. Пользователь должен зарегистрироваться до приглашения. Удалить или понизить последнего владельца нельзя.

## Задачи и комментарии

| Путь | Методы |
|---|---|
| /projects/{p}/tasks | GET → 200, страница задач. POST с обязательным title длиной 1–200 символов → 201 |
| /tasks/{t} | GET → 200. PATCH с числовой version → 200. DELETE → 204 |
| /tasks/{t}/comments | GET → 200, страница от старых комментариев к новым. POST с body длиной 1–2 000 символов → 201 |
| /comments/{c} | GET → 200. PATCH автора с body → 200. DELETE автора или владельца → 204 |

Пример создания задачи. Можно передать только title. По умолчанию сервер назначает статус todo, приоритет medium и версию 1.

```json
{
  "title": "Проверить сборку",
  "description": "Пройти сценарий регистрации",
  "priority": "high",
  "due_date": "2027-01-15T12:00:00Z"
}
```

Для назначения передайте UUID участника в assignee_id. Для снятия назначения и перевода задачи в работу используйте актуальную версию.

```json
{"version":1,"assignee_id":null,"status":"in_progress"}
```

| Из статуса | Можно перейти в |
|---|---|
| todo | in_progress, cancelled |
| in_progress | todo, done, cancelled |
| done | in_progress |
| cancelled | todo |

В списках с пагинацией ответ содержит items, total, page и page_size. По умолчанию запрашивается страница 1 по 20 элементов, максимум 100. Значение total учитывает фильтры.

```text
GET /projects/{p}/tasks?status=todo,in_progress&priority=high&sort=-priority,created_at&page=1&page_size=10
```

Можно фильтровать по assignee_id, по подстроке заголовка q без учёта регистра, по строгим границам due_after и due_before. Сортировка допускает created_at, updated_at, due_date, priority и title. Минус задаёт убывание. Приоритеты по возрастанию — low, medium, high, critical.

## Диагностика

Публичный `GET /health` проверяет процесс. `GET /health/ready` проверяет подключение к БД, при отказе возвращает 503. Оба пути работают также с префиксом /api/v1.

| HTTP | Действие клиента |
|---|---|
| 400, 413, 415 | Проверить JSON, размер тела до 1 МиБ и Content-Type |
| 401 | Проверить access-токен и при необходимости обновить сессию |
| 403 | Проверить роль и состояние аккаунта |
| 404 | Проверить UUID и членство в проекте |
| 409 | Прочитать error.code. При version_conflict заново запросить задачу и согласовать правки |
| 422 | Исправить поля из error.details |
| 429 | Дождаться окончания паузы |
| 500 | Сохранить X-Request-ID и найти запрос в логах |

Пример ответа на устаревшее изменение

```json
{"error":{"code":"version_conflict","message":"version conflict","details":[]}}
```
