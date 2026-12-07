# AWS Document Training

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-brightgreen)
![AWS SDK](https://img.shields.io/badge/AWS%20SDK-v2-yellow)
![LocalStack](https://img.shields.io/badge/LocalStack-enabled-blue)

A production-style Spring Boot application built as part of a structured AWS learning course for Java backend developers.

The project integrates with AWS services using **AWS SDK v2**, developed and tested locally with **LocalStack**, so no real AWS account is required. PostgreSQL (via Flyway) stores documents and the outbox. Redis caches document metadata, with a Resilience4j circuit breaker so a cache failure falls through to S3.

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

| Layer            | Technology                    |
|------------------|-------------------------------|
| Language         | Java 21                       |
| Framework        | Spring Boot 4.1.1             |
| AWS SDK          | AWS SDK v2 (2.25.40)          |
| Local AWS        | LocalStack                    |
| Database         | PostgreSQL 16, Flyway         |
| Cache            | Redis 7, Spring Data Redis    |
| Resilience       | Resilience4j 2.4.0            |
| Containerization | Docker / Docker Compose       |
| Build            | Maven                         |
| Utilities        | Lombok, Jackson               |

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
| Spring Cloud AWS                                            | ⬜ Pending   |
| Secrets Manager                                             | ⬜ Pending   |
| Parameter Store                                             | ⬜ Pending   |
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
     │                         (long poll, up to 10 messages)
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
                        (TTL 5 minutes)         on miss or open circuit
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
- `ProcessingStep` models a step, `ProcessingStepRepository` handles persistence, and `DynamoDbConfig` wires the client

### Redis

- `GET /api/documents/metadata` reads size and content type
- Hits are served from Redis under `doc-metadata:{key}` with a 5-minute TTL
- A miss calls S3 `HeadObject` and then writes the cache

### Circuit breaker

- `MetadataCache` wraps Redis reads and writes with a Resilience4j breaker named `redis`
- The window is count-based (10 calls). It opens when the failure rate reaches 50% after at least 5 calls, stays open for 10 seconds, then allows 3 calls in half-open
- An open circuit or a Redis error skips the cache. The metadata request still succeeds from S3
- `CircuitBreakerLogger` logs state transitions (`CLOSED` → `OPEN` → `HALF_OPEN`)

### SQS + SNS

- After the outbox publisher runs, the event is published to the SNS topic `oms-document-uploaded`
- SNS fans out to three SQS queues simultaneously
- A background consumer long-polls the `oms-documents` queue and processes up to 10 messages per receive
- The SNS envelope is unwrapped before processing
- Failed messages retry up to 3 times, then move to the Dead Letter Queue
- Poison messages (deserialization failures) are deleted immediately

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
    ├── config/
    │   ├── DynamoDbConfig.java
    │   ├── S3Config.java
    │   ├── S3PresignerConfig.java
    │   ├── SnsConfig.java
    │   └── SqsConfig.java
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

Outside `src/`, `init/` holds the LocalStack resource setup and `docker-compose.yml` starts LocalStack, PostgreSQL, and Redis.

The layers follow a clean-architecture style: `api` handles HTTP, `domain` holds business logic, and `infrastracture` contains AWS clients, persistence, the outbox publisher, and the Redis cache.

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
| Redis      | 7000      | `redis:7`                |

Database name, user, and password are all `oms`. Flyway applies `V1__create_documents_and_outbox.sql` when the application starts, so there is no manual SQL step.

The `init/` folder contains the LocalStack setup: the S3 buckets, the SQS queues (including the DLQ), the SNS topic with its queue subscriptions, and the DynamoDB table. Steps 4 to 7 below are the equivalent manual commands, useful if you want to understand what the setup creates or need to recreate a single resource.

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

### 8. Run the application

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
| `AWS_ENDPOINT` | Overrides the AWS endpoint. Set it for LocalStack, leave unset for real AWS | `http://localhost:4566` |

Local defaults in `application.yml`:

| Setting        | Value                                      |
|----------------|--------------------------------------------|
| Server port    | `8088`                                     |
| PostgreSQL     | `jdbc:postgresql://localhost:5436/oms`     |
| Redis          | `localhost:7000`, command timeout `500ms`  |
| S3 bucket      | `oms-documents`                            |
| SNS topic      | `oms-document-uploaded`                    |
| SQS queue      | `oms-documents`                            |
| DynamoDB table | `oms-document-processing`                  |

Dummy credentials (`test` / `test`) and the `us-east-1` region are enough when running against LocalStack.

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

# Read metadata (first call misses Redis and stores it for 5 minutes)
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
- **At-least-once processing**: messages are not deleted on failure, so SQS retries automatically
- **Poison message handling**: deserialization failures are deleted immediately, infrastructure failures are retried
- **Metadata cache with a circuit breaker**: Redis answers repeat metadata reads. When Redis is down or the breaker is open, the request reads S3 and the API still returns 200
- **Environment parity**: the same code runs against LocalStack and real AWS, only the endpoint config changes

---

## Troubleshooting

| Problem                                  | Likely cause and fix                                                                                          |
|------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| `Connection refused` on port 4566        | LocalStack is not running. Run `docker compose up -d` and check `docker compose ps`                           |
| `Connection refused` on port 5436 or 7000 | Postgres or Redis is not running. Both come from the same `docker compose up -d`                             |
| Flyway or Hibernate validation fails     | The database volume is from an older schema. Inspect `oms`, or recreate the `postgres_data` volume            |
| `NoSuchBucket` / `QueueDoesNotExist`     | The `init/` setup did not run, or the container was recreated. Re-run it or use steps 4 to 7                  |
| Consumer logs nothing after upload       | The event waits in `outbox_events` until the publisher runs. Then check that `oms-documents` is subscribed to the SNS topic (step 6) |
| Metadata is always a cache miss          | Redis is down or the `redis` circuit breaker is open. The response still comes from S3. Check the breaker state log |
| Presigned URL does not work from outside | The URL host must be reachable from the client, so check `AWS_ENDPOINT`                                       |
| Messages end up in the DLQ               | Processing failed 3 times. Inspect them with `awslocal sqs receive-message` on the DLQ                        |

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
Module 11 — Spring Cloud AWS                   🔄 In progress
Module 12 — Secrets Manager                    ⬜
Module 13 — Parameter Store                    ⬜
Module 14 — Lambda for Java developers         ⬜
Module 15 — API Gateway                        ⬜
Module 16 — CloudWatch logging & monitoring    ⬜
Module 17 — Infrastructure basics              ⬜
Module 18 — Deploying Spring Boot (incl. EC2)  ⬜
Module 19 — Testing AWS integrations           ⬜
Module 20 — Performance optimization           ⬜
Module 21 — Final production project           ⬜
────────────────────────────────────────────────────────
Progress:  10 of 21 modules done  ▓▓▓▓▓▓▓▓▓░░░░░░░░░░░  ~48%
(IAM, Module 3, is deferred until we reach deployment)
```
