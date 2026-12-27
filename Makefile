.PHONY: run test lint format migrate smoke
PYTHON ?= python
run:
	docker compose up --build
test:
	mvn test
lint:
	mvn -Dmaven.compiler.failOnWarning=true test-compile spotless:check pmd:check
	$(PYTHON) -m ruff check tests
	$(PYTHON) -m ruff format --check tests
	shellcheck tests/acceptance/cold-start.sh
	shfmt -i 4 -d tests/acceptance/cold-start.sh
format:
	mvn spotless:apply
	$(PYTHON) -m ruff check --fix tests
	$(PYTHON) -m ruff format tests
	shfmt -i 4 -w tests/acceptance/cold-start.sh
migrate:
	docker compose up -d --build app
smoke:
	python tests/acceptance/smoke.py
