# Local workflow. Needs Docker (Compose v2), Java 21+ (Gradle fetches JDK 25 itself) and make.
COMPOSE := docker compose -f infra/compose/compose.yaml
GRADLEW := ./gradlew

.DEFAULT_GOAL := help
.PHONY: help env up down clean build test smoke traffic logs ps lock domain-check alerts-check

help: ## Show the available targets
	@grep -E '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "} {printf "  %-13s %s\n", $$1, $$2}'

# Appends the settings that .env lacks, so an existing one keeps working after an update.
env:
	@touch infra/compose/.env
	@grep -E '^[A-Z_]+=' infra/compose/.env.example | while IFS= read -r line; do \
		name=$${line%%=*}; \
		grep -q "^$$name=" infra/compose/.env || { echo "$$line" >> infra/compose/.env; echo "added $$name to infra/compose/.env"; }; \
	done

build: ## Build the service jars
	$(GRADLEW) bootJar

up: env build ## Build and start everything, wait until healthy
	$(COMPOSE) up -d --build --wait --wait-timeout 300

down: ## Stop everything (keeps the database volume)
	$(COMPOSE) down

clean: ## Stop everything and delete local data
	$(COMPOSE) down -v

smoke: ## Check the running stack end to end
	infra/compose/smoke-test.sh

traffic: ## Send light traffic for 5 minutes, so the dashboards have something to show
	infra/compose/traffic.sh

test: ## Format check, static analysis and all tests (integration tests need Docker)
	$(GRADLEW) build

logs: ## Follow container logs
	$(COMPOSE) logs -f

ps: ## Show container status
	$(COMPOSE) ps

lock: ## Refresh gradle.lockfile files after changing dependencies
	$(GRADLEW) resolveAndLockAll --write-locks

alerts-check: ## Test the alert rules, and check that each has a runbook
	tools/check-alerts.sh

domain-check: ## Replay the DOMAIN.md worked examples
	java tools/domain-check/DomainCheck.java DOMAIN.md
	java tools/domain-check/DomainCheck.java tools/domain-check/testdata/broken.md
