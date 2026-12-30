# FlagPole developer commands. Run `make help` for the list.
# Works with GNU Make 3.81 (the macOS default).
.DEFAULT_GOAL := help
SHELL := /bin/bash

COMPOSE := docker compose -f deploy/compose.yaml
GRADLE := ./gradlew
# Seconds `make up` waits for the containers to become healthy.
UP_TIMEOUT ?= 90

.PHONY: help tools up down test test-unit build lint bench server demo-api measure publish-local test-ui replicas

help: ## Show this help
	@awk 'BEGIN {FS = ":.*## "} /^[a-z-]+:.*## / {printf "  \033[36m%-13s\033[0m %s\n", $$1, $$2}' $(MAKEFILE_LIST)

tools: ## Check that the required tools are installed
	@scripts/check-tools.sh

up: ## Start Postgres and Redis and wait until they are healthy
	$(COMPOSE) up -d --wait --wait-timeout $(UP_TIMEOUT)

down: ## Stop Postgres and Redis (data volumes are kept)
	$(COMPOSE) down

test: ## Run all tests
	$(GRADLE) test

test-ui: ## Test the dashboard's JavaScript (needs Node 22 or newer, no packages)
	node --test 'flagpole-server/src/test/js/*.test.mjs'

test-unit: ## Run only the tests that don't need Docker
	$(GRADLE) test -PunitOnly

server: ## Run the server on http://127.0.0.1:8080 (needs `make up`)
	$(GRADLE) :flagpole-server:bootRun

replicas: ## Run two servers behind HAProxy on http://127.0.0.1:8090 (needs `make up`)
	@scripts/replicas.sh

demo-api: ## Create, edit, evaluate and switch off a flag with curl (needs `make server`)
	@scripts/demo-admin-api.sh

publish-local: ## Put the SDK in ~/.m2, so other projects on this machine can import it
	$(GRADLE) publishToMavenLocal

measure: ## Measure the server and the SDK in a throwaway database (needs `make up`)
	@scripts/measure-server.sh

lint: ## Check formatting (fix with ./gradlew spotlessApply)
	$(GRADLE) spotlessCheck

bench: ## Run the evaluation benchmarks (JMH, about 3 minutes)
	$(GRADLE) :flagpole-core:jmh
	@echo "Results: flagpole-core/build/results/jmh/results.json"

build: ## Compile, check formatting, run all tests and checks, build jars
	$(GRADLE) build
