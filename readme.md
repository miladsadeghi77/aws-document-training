# AWS Document Training

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-brightgreen)
![Spring Cloud AWS](https://img.shields.io/badge/Spring%20Cloud%20AWS-4.2.2-blue)
![LocalStack](https://img.shields.io/badge/LocalStack-enabled-blue)

A production-style Spring Boot application built as part of a structured AWS learning course for Java backend developers.

The project integrates with AWS through **Spring Cloud AWS** (AWS SDK v2 under the hood), developed and tested locally with **LocalStack**, so no real AWS account is required. PostgreSQL (via Flyway) stores documents and the outbox, with DB credentials loaded from **Secrets Manager**. Non-secret environment values (Redis host/port, cache TTL) come from **Parameter Store**. Redis caches document metadata, with a Resilience4j circuit breaker so a cache failure falls through to S3.

---

## Table of Contents

- [Tech Stack](#tech-stack)
- [AWS Services Covered](#aws-services-covered)
- [Architecture](#architecture)
- [Features](#features)
- [Project Structure](#project-structure)
- [Local Setup](#local-setup)
- [Configuration](#configuration)
- [API Endpoints](#api-endpoints)
- [Quick Test](#quick-test)
- [Key Design Decisions](#key-design-decisions)
- [Troubleshooting](#troubleshooting)
- [Course Progress](#course-progress)

---

## Tech Stack

| Layer            | Technology                         |
|------------------|------------------------------------|
| Language         | Java 21                            |
| Framework        | Spring Boot 4.1.1                  |
| AWS integration  | Spring Cloud AWS 4.2.2             |
| Local AWS        | LocalStack                         |
| Database         | PostgreSQL 16, Flyway              |
| Secrets          | AWS Secrets Manager                |
| Config           | AWS Systems Manager Parameter Store|
| Cache            | Redis 7, Spring Data Redis         |
| Resilience       | Resilience4j 2.4.0                 |
| Containerization | Docker / Docker Compose            |
| Build            | Maven                              |
| Utilities        | Lombok, Jackson                    |

---

## AWS Services Covered

| Service                                                     | Status      |
|-------------------------------------------------------------|-------------|
| S3: Upload, Download, Streaming, Presigned URLs             | ✅ Complete  |
| SQS: Async messaging, DLQ, Long polling                     | ✅ Complete  |
| SNS: Pub/Sub, Fan-out pattern, Envelope unwrapping          | ✅ Complete  |
| Event-driven patterns: Outbox, Correlation IDs/MDC          | ✅ Complete  |
| DynamoDB: Key design, Query vs Scan, GSI, Idempotency       | ✅ Complete  |
| RDS with Spring Boot (PostgreSQL, Flyway)                   | ✅ Complete  |
| ElastiCache (Redis) and a Resilience4j circuit breaker      | ✅ Complete  |
| Spring Cloud AWS (S3, SQS, SNS, DynamoDB, Secrets, SSM)     | ✅ Complete  |
| Secrets Manager (DB credentials via `spring.config.import`) | ✅ Complete  |
| Parameter Store (Redis + cache TTL under `/oms/dev/`)       | ✅ Complete  |
| Lambda                                                      | ⬜ Pending   |
| API Gateway                                                 | ⬜ Pending   |
| CloudWatch                                                  | ⬜ Pending   |


---

## Architecture

```
HTTP Client
     │
     ▼
DocumentController
     │
     ├── POST /upload ──────────────► DocumentUseCase
     │                                      │
     │                          ┌───────────┴────────────┐
     │                          ▼                        ▼
     │                   S3StorageService          PostgreSQL
     │                   (put object)              documents + outbox_events
     │                          │                   (one transaction)
     │                          ▼                        │
     │                   LocalStack S3                   │  every 5s
     │                   (oms-documents)                 ▼
     │                                          OutboxPublisher
     │                                                  │
     │                                                  ▼
     │                                         SNS: oms-document-uploaded
     │                                    ┌─────────────┼──────────────────┐
     │                                    ▼             ▼                  ▼
     │                              oms-documents  oms-email-notifications  oms-analytics
     │                                    │
     │                                    ▼
     │                         DocumentProcessingConsumer
     │                         (@SqsListener + @SnsNotificationMessage)
     │                                    │
     │                                    ▼
     │                            DocumentProcessor
     │                         (S3 HeadObject + DynamoDB step)
     │
     └── GET /metadata ─────────► DocumentMetadataService
                                        │
                                        ▼
                                  MetadataCache
                                  (circuit breaker "redis")
                                        │
                              ┌─────────┴──────────┐
                              ▼                    ▼
                           Redis hit            S3 HeadObject
                     (TTL from Parameter Store) on miss or open circuit
```

---

## Features

### S3

- Upload files via `POST /api/documents/upload`
- Stream download via `GET /api/documents/download/**`
- Generate a presigned download URL via `GET /api/documents/presigned-download-url`
- Generate a presigned upload URL via `GET /api/documents/presigned-upload-url`

### PostgreSQL and Flyway

- `documents` and `outbox_events` are created by `src/main/resources/db/migration/V1__create_documents_and_outbox.sql`
- Hibernate runs with `ddl-auto: validate`, so the schema comes from Flyway, not from entity generation
- An upload writes the S3 object, then the document row and a `PENDING` outbox event in one transaction
- `OutboxPublisher` publishes pending events to SNS and retries failed ones

### DynamoDB

- Processing steps are stored in the `oms-document-processing` table, keyed by `documentKey` (partition) and `step` (sort)
- `ProcessingStep` is the domain model; `ProcessingStepEntity` is the `@DynamoDbBean` mapping
- `ProcessingStepRepository` uses the autoconfigured `DynamoDbEnhancedClient` (conditional put for idempotency)

### Secrets Manager

- Datasource username and password come from secret `oms/db` via `spring.config.import: aws-secretsmanager:oms/db`
- Secret JSON keys are `db.username` and `db.password` (LocalStack values: `oms` / `oms`)
- JDBC URL remains configurable with `DB_URL` (default `jdbc:postgresql://localhost:5436/oms`)

### Parameter Store

- Imported with `spring.config.import: aws-parameterstore:/oms/dev/`
- Path prefix `/oms/dev/` is stripped, so parameters become Spring properties:
  - `/oms/dev/redis.host` → `redis.host`
  - `/oms/dev/redis.port` → `redis.port`
  - `/oms/dev/cache.metadata-ttl-minutes` → `cache.metadata-ttl-minutes`
- Created by `init/05-create-ssm-parameter.sh` (LocalStack defaults: `localhost`, `6380`, `5`)

### Redis

- Host and port come from Parameter Store (`${redis.host}`, `${redis.port}`)
- `GET /api/documents/metadata` reads size and content type
- Hits are served from Redis under `doc-metadata:{key}`
- Cache TTL is driven by `cache.metadata-ttl-minutes` from Parameter Store (default seed: 5 minutes)
- A miss calls S3 `HeadObject` and then writes the cache

### Circuit breaker

- `MetadataCache` wraps Redis reads and writes with a Resilience4j breaker named `redis`
- The window is count-based (10 calls). It opens when the failure rate reaches 50% after at least 5 calls, stays open for 10 seconds, then allows 3 calls in half-open
- An open circuit or a Redis error skips the cache. The metadata request still succeeds from S3
- `CircuitBreakerLogger` logs state transitions (`CLOSED` → `OPEN` → `HALF_OPEN`)

### SQS + SNS

- After the outbox publisher runs, the event is published to SNS with `SnsTemplate`
- SNS fans out to three SQS queues simultaneously
- `DocumentProcessingConsumer` uses `@SqsListener` with acknowledgement mode `ON_SUCCESS`
- `@SnsNotificationMessage` unwraps the SNS envelope into `DocumentUploadedEvent`
- Failed processing is not acknowledged, so SQS retries; after 3 receives the message moves to the DLQ

### Spring Cloud AWS

- Starters: `sqs`, `sns`, `dynamodb`, `s3`, `secrets-manager`, `parameter-store`
- Clients and templates are autoconfigured; LocalStack endpoints live under `spring.cloud.aws.*`
- S3 uses path-style access for LocalStack (`path-style-access-enabled: true`)

---

## Project Structure

```
src/main/java/com/miladsadeghi/awsdocument/
├── api/
│   ├── Controller/
│   │   └── DocumentController.java
│   ├── dto/
│   │   └── DocumentUploadResponse.java
│   ├── error/
│   │   ├── ErrorHandler.java
│   │   └── ErrorResponse.java
│   └── filter/
│       └── CorrelationIdFilter.java
├── common/
│   └── logging/
│       └── CorrelationContext.java
├── domain/
│   ├── exception/
│   │   ├── DocumentNotFoundException.java
│   │   └── StorageException.java
│   ├── model/
│   │   ├── DocumentMetadata.java
│   │   ├── DocumentUploadedEvent.java
│   │   ├── FileDownloadResult.java
│   │   └── ProcessingStep.java
│   ├── service/
│   │   ├── DocumentMetadataService.java
│   │   ├── DocumentProcessor.java
│   │   └── S3StorageService.java
│   └── usecase/
│       └── DocumentUseCase.java
└── infrastracture/
    ├── cache/
    │   ├── CircuitBreakerLogger.java
    │   └── MetadataCache.java
    ├── dynamodb/
    │   └── ProcessingStepEntity.java
    ├── outbox/
    │   └── OutboxPublisher.java
    ├── persistance/
    │   ├── entity/
    │   │   ├── Document.java
    │   │   ├── DocumentStatus.java
    │   │   ├── OutboxEvent.java
    │   │   └── OutboxStatus.java
    │   └── repository/
    │       ├── DocumentRepository.java
    │       └── OutboxEventRepository.java
    ├── sns/
    │   ├── model/
    │   │   └── SnsEnvelope.java
    │   └── publisher/
    │       └── SnsMessagePublisher.java
    ├── sqs/
    │   └── consumer/
    │       └── DocumentProcessingConsumer.java
    └── ProcessingStepRepository.java

src/main/resources/
├── application.yml
└── db/migration/
    └── V1__create_documents_and_outbox.sql
```

Outside `src/`, `init/` holds the LocalStack resource setup (including SSM parameters in `05-create-ssm-parameter.sh`) and `docker-compose.yml` starts LocalStack, PostgreSQL, and Redis. Create the DB secret with the commands in `create-secrectsmanager.txt` (secret payload: `secret.json`).

The layers follow a clean-architecture style: `api` handles HTTP, `domain` holds business logic, and `infrastracture` contains messaging, DynamoDB persistence, the outbox publisher, and the Redis cache. AWS clients are provided by Spring Cloud AWS autoconfiguration.

---

## Local Setup

### Prerequisites

- Java 21
- Docker Desktop
- AWS CLI
- Maven

### 1. Start LocalStack, PostgreSQL, and Redis

```bash
docker compose up -d
```

This starts:

| Service    | Host port | Image                    |
|------------|-----------|--------------------------|
| LocalStack | 4566      | `localstack/localstack`  |
| PostgreSQL | 5436      | `postgres:16-alpine`     |
| Redis      | 6380      | `redis:7`                |

Database name, user, and password are all `oms`. Flyway applies `V1__create_documents_and_outbox.sql` when the application starts, so there is no manual SQL step. At runtime the app reads username/password from Secrets Manager secret `oms/db`.

The `init/` folder contains the LocalStack setup: the S3 buckets, the SQS queues (including the DLQ), the SNS topic with its queue subscriptions, the DynamoDB table, and Parameter Store values under `/oms/dev/`. Steps 4 to 9 below are the equivalent manual commands, useful if you want to understand what the setup creates or need to recreate a single resource.

### 2. Configure dummy AWS credentials

```bash
aws configure
# Access Key ID:     test
# Secret Access Key: test
# Region:            us-east-1
# Output format:     json
```

### 3. Set up the `awslocal` alias

**PowerShell**

```powershell
function awslocal { aws --endpoint-url http://localhost:4566 $args }
```

**Bash / Zsh**

```bash
alias awslocal='aws --endpoint-url http://localhost:4566'
```

### 4. Create S3 buckets (manual alternative to `init/`)

```bash
awslocal s3 mb s3://oms-documents
awslocal s3 mb s3://oms-reports
```

### 5. Create SQS queues

**PowerShell**

```powershell
# Dead Letter Queue first
awslocal sqs create-queue --queue-name oms-documents-dlq

# Main queue with DLQ attached
awslocal sqs create-queue `
  --queue-name oms-documents `
  --attributes '{"RedrivePolicy":"{\"deadLetterTargetArn\":\"arn:aws:sqs:us-east-1:000000000000:oms-documents-dlq\",\"maxReceiveCount\":\"3\"}"}'

# Additional queues for fan-out
awslocal sqs create-queue --queue-name oms-email-notifications
awslocal sqs create-queue --queue-name oms-analytics
```

**Bash / Zsh** (use `\` for line continuation instead of the backtick)

```bash
awslocal sqs create-queue --queue-name oms-documents-dlq

awslocal sqs create-queue \
  --queue-name oms-documents \
  --attributes '{"RedrivePolicy":"{\"deadLetterTargetArn\":\"arn:aws:sqs:us-east-1:000000000000:oms-documents-dlq\",\"maxReceiveCount\":\"3\"}"}'

awslocal sqs create-queue --queue-name oms-email-notifications
awslocal sqs create-queue --queue-name oms-analytics
```

### 6. Create SNS topic and subscribe queues

```bash
awslocal sns create-topic --name oms-document-uploaded

for q in oms-documents oms-email-notifications oms-analytics; do
  awslocal sns subscribe \
    --topic-arn arn:aws:sns:us-east-1:000000000000:oms-document-uploaded \
    --protocol sqs \
    --notification-endpoint arn:aws:sqs:us-east-1:000000000000:$q
done
```

On PowerShell, run the `awslocal sns subscribe` command once per queue, using the same flags with a backtick for line continuation.

### 7. Create the DynamoDB table

Created by `init/04-create-table-dynamodb.sh`. Manual equivalent:

```bash
awslocal dynamodb create-table \
  --table-name oms-document-processing \
  --attribute-definitions "AttributeName=documentKey,AttributeType=S" "AttributeName=step,AttributeType=S" \
  --key-schema "AttributeName=documentKey,KeyType=HASH" "AttributeName=step,KeyType=RANGE" \
  --billing-mode PAY_PER_REQUEST
```

On PowerShell, replace the `\` line continuations with a backtick.

| Table                     | Partition key     | Sort key   | Billing          |
|---------------------------|-------------------|------------|------------------|
| `oms-document-processing` | `documentKey` (S) | `step` (S) | `PAY_PER_REQUEST` |

### 8. Create the Secrets Manager secret (DB credentials)

```bash
awslocal secretsmanager create-secret --name oms/db --secret-string file://secret.json
awslocal secretsmanager get-secret-value --secret-id oms/db
```

`secret.json` in the project root:

```json
{"db.username": "oms", "db.password": "oms"}
```

### 9. Create Parameter Store values (non-secret config)

Created by `init/05-create-ssm-parameter.sh`. Manual equivalent:

```bash
awslocal ssm put-parameter --name /oms/dev/redis.host --value localhost --type String
awslocal ssm put-parameter --name /oms/dev/redis.port --value 6380 --type String
awslocal ssm put-parameter --name /oms/dev/cache.metadata-ttl-minutes --value 5 --type String
```

To change a value later, add `--overwrite`. List with:

```bash
awslocal ssm get-parameters-by-path --path /oms/dev
```

### 10. Run the application

**PowerShell**

```powershell
$env:AWS_ENDPOINT="http://localhost:4566"
./mvnw spring-boot:run
```

**Bash / Zsh**

```bash
AWS_ENDPOINT=http://localhost:4566 ./mvnw spring-boot:run
```

The application listens on port **8088**.

---

## Configuration

| Variable       | Description                                                                 | Example                 |
|----------------|-----------------------------------------------------------------------------|-------------------------|
| `AWS_ENDPOINT` | Overrides AWS service endpoints under `spring.cloud.aws.*` for LocalStack   | `http://localhost:4566` |
| `DB_URL`       | Optional JDBC URL override                                                  | `jdbc:postgresql://localhost:5436/oms` |
| `AWS_REGION`   | Region used by Spring Cloud AWS                                             | `us-east-1`             |

Local defaults in `application.yml`:

| Setting              | Value                                           |
|----------------------|-------------------------------------------------|
| Server port          | `8088`                                          |
| PostgreSQL URL       | `jdbc:postgresql://localhost:5436/oms` (`DB_URL`) |
| DB username/password | from Secrets Manager `oms/db`                   |
| Redis host/port      | from Parameter Store `/oms/dev/redis.*`         |
| Metadata cache TTL   | from Parameter Store `/oms/dev/cache.metadata-ttl-minutes` |
| Redis command timeout| `500ms`                                         |
| S3 bucket            | `oms-documents`                                 |
| SNS topic            | `oms-document-uploaded`                         |
| SQS queue            | `oms-documents`                                 |
| DynamoDB table       | `oms-document-processing`                       |
| Spring Cloud AWS     | `spring.cloud.aws.{s3,sqs,sns,dynamodb,secretsmanager,parameterstore}.endpoint` |
| Config imports       | `aws-secretsmanager:oms/db`, `aws-parameterstore:/oms/dev/` |

Dummy AWS credentials (`test` / `test`) and the `us-east-1` region are enough when running against LocalStack.

The Redis circuit breaker is configured under `resilience4j.circuitbreaker.instances.redis`: sliding window 10, minimum 5 calls, 50% failure rate, 10 seconds open, 3 permitted calls in half-open.

---

## API Endpoints

| Method | Endpoint                                        | Description                          |
|--------|-------------------------------------------------|--------------------------------------|
| POST   | `/api/documents/upload`                         | Upload a file to S3                  |
| GET    | `/api/documents/download/**`                    | Stream download a file by key        |
| GET    | `/api/documents/presigned-download-url?key=`    | Get a presigned download URL         |
| GET    | `/api/documents/presigned-upload-url?filename=` | Get a presigned upload URL           |
| GET    | `/api/documents/metadata?key=`                  | Size and content type (Redis, then S3) |

---

## Quick Test

```bash
# Upload a file (the multipart field name is "file")
curl -F "file=@./sample.pdf" http://localhost:8088/api/documents/upload

# Get a presigned download URL
curl "http://localhost:8088/api/documents/presigned-download-url?key=<your-key>"

# Read metadata (first call misses Redis; TTL comes from Parameter Store)
curl "http://localhost:8088/api/documents/metadata?key=<your-key>"

# Check that the event reached the queues
awslocal sqs get-queue-attributes \
  --queue-url http://localhost:4566/000000000000/oms-analytics \
  --attribute-names ApproximateNumberOfMessages
```

After an upload, the outbox publisher sends the event on its 5-second schedule. The application log should then show the `DocumentProcessor` report.

---

## Key Design Decisions

- **Transactional outbox**: the document row and the `DocumentUploaded` event commit together. SNS is published later by `OutboxPublisher`, so a crash after the upload does not lose the event
- **Streaming downloads**: files are served via `StreamingResponseBody` to avoid loading large files into the heap
- **Presigned URLs**: direct client-to-S3 transfers keep Spring Boot out of the data path
- **SNS fan-out**: a single publish triggers all downstream consumers simultaneously
- **At-least-once processing**: `@SqsListener` acknowledgement mode `ON_SUCCESS` leaves failed messages for SQS retry / DLQ
- **SNS envelope unwrapping**: `@SnsNotificationMessage` maps the SNS payload directly to `DocumentUploadedEvent`
- **Secrets outside the repo runtime config**: DB credentials are resolved from Secrets Manager at startup
- **Non-secret config in Parameter Store**: Redis connection and cache TTL are environment values under `/oms/dev/`, not hard-coded in `application.yml`
- **Metadata cache with a circuit breaker**: Redis answers repeat metadata reads. When Redis is down or the breaker is open, the request reads S3 and the API still returns 200
- **Environment parity**: the same code runs against LocalStack and real AWS; LocalStack only needs `AWS_ENDPOINT` (and path-style S3)

---

## Troubleshooting

| Problem                                   | Likely cause and fix                                                                                          |
|-------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| `Connection refused` on port 4566         | LocalStack is not running. Run `docker compose up -d` and check `docker compose ps`                           |
| `Connection refused` on port 5436 or 6380 | Postgres or Redis is not running. Both come from the same `docker compose up -d`                             |
| App fails resolving `db.username` / password | Secret `oms/db` is missing. Create it with step 8 (`create-secrectsmanager.txt`)                           |
| App fails resolving `redis.host` / `redis.port` / cache TTL | Parameter Store path `/oms/dev/` is missing. Run step 9 or `init/05-create-ssm-parameter.sh` |
| Flyway or Hibernate validation fails      | The database volume is from an older schema. Inspect `oms`, or recreate the `postgres_data` volume            |
| `NoSuchBucket` / `QueueDoesNotExist`      | The `init/` setup did not run, or the container was recreated. Re-run it or use steps 4–7                     |
| Consumer logs nothing after upload        | The event waits in `outbox_events` until the publisher runs. Then check that `oms-documents` is subscribed to the SNS topic (step 6) |
| Metadata is always a cache miss           | Redis is down or the `redis` circuit breaker is open. The response still comes from S3. Check the breaker state log |
| Presigned URL does not work from outside  | The URL host must be reachable from the client (`http://localhost:4566/...` with path-style). Check `AWS_ENDPOINT` |
| Messages end up in the DLQ                | Processing failed 3 times. Inspect them with `awslocal sqs receive-message` on the DLQ                        |

---

## Course Progress

This project is part of a structured AWS for Java Backend Developers course.

```
Module 1  — LocalStack Fundamentals            ✅ Complete
Module 2  — AWS CLI                            ✅ Merged into Module 1
Module 3  — IAM basics for developers          ⏭️ Deferred (needs real AWS)
Module 4  — S3 with Spring Boot                ✅ Complete
             Upload · Download & streaming · Presigned URLs
Module 5  — SQS                                ✅ Complete
             Queues, DLQ, long polling · Consumer · Deserialization
Module 6  — SNS                                ✅ Complete
             Fan-out · Envelope unwrapping
Module 7  — Event-driven Architecture          ✅ Complete
             Outbox pattern · Correlation IDs & MDC
Module 8  — DynamoDB                           ✅ Complete
             Key design, Query vs Scan, GSI · Idempotent consumer
────────────────────────────────────────────────────────
Module 9  — RDS with Spring Boot               ✅ Complete
             PostgreSQL · Flyway · documents and outbox tables
Module 10 — ElastiCache                        ✅ Complete
             Redis metadata cache · Circuit breaker
Module 11 — Spring Cloud AWS                   ✅ Complete
             S3 · SQS (@SqsListener) · SNS (SnsTemplate) · DynamoDB Enhanced Client
Module 12 — Secrets Manager                    ✅ Complete
             spring.config.import · DB credentials from oms/db
Module 13 — Parameter Store                    ✅ Complete
             /oms/dev path import · redis.host/port · cache.metadata-ttl-minutes
Module 14 — Lambda for Java developers         🔄 Starting now
Module 15 — API Gateway                        ⬜
Module 16 — CloudWatch logging & monitoring    ⬜
Module 17 — Infrastructure basics              ⬜
Module 18 — Deploying Spring Boot (incl. EC2)  ⬜
Module 19 — Testing AWS integrations           ⬜
Module 20 — Performance optimization           ⬜
Module 21 — Final production project           ⬜
────────────────────────────────────────────────────────
Progress:  13 of 21 modules done  ▓▓▓▓▓▓▓▓▓▓▓▓░░░░░░░░  ~62%
(IAM, Module 3, is deferred until we reach deployment)
```
