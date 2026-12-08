# Mini Flight Booking Service

A reliability-focused **Spring Modulith** backend service demonstrating production-grade **seat concurrency control**, **Redis TTL temporary seat holds with Lua atomic release**, **idempotent booking orchestration**, and a **PostgreSQL-backed Transactional Outbox** — verified end-to-end with **Testcontainers** and **JaCoCo**.

---

## Architecture & Module Boundaries

The application is structured as a **strictly bounded Modular Monolith** using **Spring Boot 4.1.1** and **Spring Modulith 2.1.1**. Every module communicates exclusively through public facades, named DTO/exception interfaces, or domain events — verified automatically on every build via `ModularityTests` (`ApplicationModules.verify()`).

```mermaid
flowchart TD
    subgraph API["REST Layer"]
        FC["FlightController<br/>/api/v1/flights"]
        BC["BookingController<br/>/api/v1/bookings"]
    end

    subgraph Flight["Module: flight"]
        FF["FlightFacade"]
        SH["SeatHoldStore<br/>(Redis SET NX EX + Lua CAS Delete)"]
        FR["FlightSeat PESSIMISTIC_WRITE<br/>+ Flight Atomic Seat Counter"]
    end

    subgraph Booking["Module: booking"]
        BF["BookingFacade + BookingTransactionOrchestrator"]
        IDEM["IdempotencyService<br/>(idempotency_records + Redis Lock)"]
        BE["booking :: event<br/>BookingConfirmedEvent<br/>BookingCancelledEvent"]
    end

    subgraph Payment["Module: payment"]
        PF["PaymentFacade<br/>(Charge & Refund)"]
        PS["PricingStrategyFactory<br/>(Standard / VIP / Children)"]
    end

    subgraph Outbox["Spring Modulith Transactional Outbox"]
        EP[("event_publication<br/>(PostgreSQL)")]
    end

    subgraph Notification["Module: notification"]
        NL["BookingEventListener<br/>(@ApplicationModuleListener)"]
        NS["NotificationSender + NotificationLog"]
    end

    FC --> FF
    BC --> BF
    BF --> IDEM
    BF --> FF
    BF --> PF
    BF -. "Same DB TX" .-> EP
    EP -. "REQUIRES_NEW + Retry" .-> NL
    NL -. "Depends only on booking :: event" .-> BE
    NL --> NS
    FF --> SH
    FF --> FR
    PF --> PS
```

### Module Dependency Rules
| Module | Exposed Interfaces | Allowed Dependencies |
| :--- | :--- | :--- |
| **`flight`** | `FlightFacade`, `dto`, `exception` | `common`, `common :: exception` |
| **`payment`** | `PaymentFacade`, `CustomerType`, `PaymentMethod`, `dto`, `exception` | `common`, `common :: exception` |
| **`booking`** | `BookingFacade`, `dto`, `event`, `exception` | `flight`, `payment`, `common` (+ their `dto`/`exception`) |
| **`notification`** | *(event consumer only)* | `booking :: event`, `common`, `common :: exception` |
| **`common`** *(open)* | `BusinessException`, `ErrorResponse`, `GlobalExceptionHandler`, `RedisConfig` | *(none)* |

---

## Core Engineering Highlights

1. **Temporary Seat Hold (Redis TTL + Lua Atomic Release)**
   - Seats can be temporarily locked via `POST /api/v1/flights/{flightId}/seats/{seatNumber}/hold` using Redis `SET NX EX` (`app.seat-hold.ttl`, default `PT10M`).
   - Ownership is verified via an opaque `holdToken` (`UUID`) and released atomically via a **Redis Lua compare-and-delete script**, preventing a slow or stale caller from deleting another user's lock after TTL expiration.
   - Hold cleanup during booking confirmation is bound to `TransactionSynchronization.afterCommit`, avoiding premature lock eviction if a database transaction rolls back.

2. **Multi-Layer Concurrency Control (Zero False Contention)**
   - **Layer 1 (Redis)**: Fast rejection of concurrent requests targeting the same seat (`409 Conflict`) before hitting PostgreSQL.
   - **Layer 2 (PostgreSQL Row Lock + Atomic Counter)**: `FlightSeat` is locked per row with `LockModeType.PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`), while `flights.available_seats` is updated atomically via `UPDATE flights SET available_seats = available_seats - 1 WHERE id = :flightId AND available_seats > 0`. Concurrent bookings on **different seats** of the same flight never cause false optimistic-locking failures.

3. **Idempotent Booking API (`Idempotency-Key`)**
   - `POST /api/v1/bookings` accepts an optional `Idempotency-Key` header.
   - A short-lived Redis in-flight lock prevents concurrent double-clicks, while `idempotency_records` (storing a SHA-256 request hash and serialized `BookingResponse`) is persisted inside the **same ACID transaction** as the booking and payment:
     - Same key + same payload → replays the original response (`200 OK` with `Idempotency-Replayed: true`), avoiding duplicate bookings or double charges.
     - Same key + different payload → `409 Conflict`.

4. **Transactional Outbox & Reliable Async Delivery**
   - `BookingConfirmedEvent` and `BookingCancelledEvent` are recorded in PostgreSQL's `event_publication` table atomically with the booking state change.
   - `BookingEventListener` uses Spring Modulith's `@ApplicationModuleListener` (`@Async` + `Propagation.REQUIRES_NEW`). Failed deliveries record a `FAILED` audit row in `notification_logs` (via an independent `REQUIRES_NEW` recorder) and rethrow so the event stays incomplete (`completion_date IS NULL`) for `IncompleteEventPublications` resubmission and automatic restart recovery (`spring.modulith.events.republish-outstanding-events-on-restart=true`).

5. **Schema Governance with Flyway**
   - All tables—including `idempotency_records` and Spring Modulith's `event_publication`—are managed by Flyway (`V1__init_schema.sql`) and strictly verified at startup with `spring.jpa.hibernate.ddl-auto=validate` across both local Docker and Testcontainers integration tests.

---

## REST API Endpoints

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/v1/flights/{flightId}` | Retrieve flight metadata and available seat count |
| `GET` | `/api/v1/flights/{flightId}/seats` | Get seat map with live status (`AVAILABLE`, `HELD`, `RESERVED`) |
| `POST` | `/api/v1/flights/{flightId}/seats/{seatNumber}/hold` | Acquire a temporary Redis TTL seat hold (`201 Created`, returns `holdToken`) |
| `DELETE` | `/api/v1/flights/{flightId}/seats/{seatNumber}/hold` | Release an active seat hold (`X-Hold-Token` header, Lua-checked) |
| `POST` | `/api/v1/bookings` | Book & pay (supports optional `holdToken` body field & `Idempotency-Key` header) |
| `GET` | `/api/v1/bookings/{bookingCode}` | Retrieve booking details by PNR code |
| `GET` | `/api/v1/bookings?email={email}` | List customer bookings ordered by creation time |
| `POST` | `/api/v1/bookings/{bookingId}/cancel?reason={reason}` | Cancel confirmed booking, release seat, refund payment & publish cancellation event |

All validation, domain, and concurrency errors return a unified `ErrorResponse` JSON payload (`400`, `404`, `409`, `500`).

---

## Verification & JaCoCo Test Coverage

Tests are cleanly split via JUnit 5 tags into fast unit/architecture tests (`test`) and Docker-backed Testcontainers suites (`integrationTest`, running against real **PostgreSQL 17** and **Redis 7** containers):

- **Unit & Modulith Suite (`./gradlew test`)**: **110 tests** passed, 0 failed, 0 skipped
  - Includes `ModularityTests` (`ApplicationModules.verify()` + PlantUML diagram generation in `build/spring-modulith-docs/`)
  - Boundary-value & equivalence-partitioning validation tests, Redis Lua store tests, idempotency hash/replay tests, pricing strategy tests, controller MockMvc tests, and exception handler tests
- **Integration Suite (`./gradlew integrationTest`)**: **14 tests** across 6 Testcontainers suites passed, 0 failed, 0 skipped
  - `MiniFlightBookingServiceApplicationTests` — full Spring Boot context & Flyway + `ddl-auto=validate` verification
  - `BookingEndToEndIT` — booking, querying, cancellation + payment `REFUNDED` + seat release, and payment-limit compensation
  - `SeatHoldAndConcurrencyIT` — temporary hold flow, Lua safe unlock, 10-thread same-seat contention (`1` succeeded / `9` rejected), and 6-thread different-seat concurrency (`6/6` succeeded)
  - `SeatHoldExpirationIT` — automatic seat availability restoration upon Redis TTL expiration (`Awaitility`)
  - `IdempotencyIT` — sequential replay, concurrent double-click protection, and payload mismatch `409 Conflict`
  - `TransactionalOutboxIT` — outbox completion verification, transient failure → `FAILED` audit + `IncompleteEventPublications` resubmission recovery, and rollback atomicity

### Measured JaCoCo Coverage

> Measured on business code (excluding `Application`, `config`, `dto`, `event`, exception types, and Lombok `@Generated` boilerplate). Enforced in CI via `jacocoTestCoverageVerification` (minimum `0.80` line ratio).

| Scope | Line Coverage | Instruction Coverage | Branch Coverage | Method Coverage |
| :--- | :---: | :---: | :---: | :---: |
| **Unit Tests (`jacocoTestReport`)** | **87.15%** (536 / 615) | **86.75%** (2194 / 2529) | **71.84%** (125 / 174) | **80.00%** (96 / 120) |
| **Aggregated: Unit + Integration (`jacocoAggregatedReport`)** | **93.82%** (577 / 615) | **93.12%** (2355 / 2529) | **78.74%** (137 / 174) | **92.50%** (111 / 120) |

#### Aggregated Coverage by Internal Package
| Package | Line Coverage | Instruction Coverage | Branch Coverage |
| :--- | :---: | :---: | :---: |
| `booking.internal` | **96.9%** (218 / 225) | **96.0%** (856 / 892) | **81.5%** (44 / 54) |
| `flight.internal` | **89.7%** (156 / 174) | **91.2%** (707 / 775) | **80.6%** (58 / 72) |
| `payment.internal` | **98.7%** (74 / 75) | **98.0%** (244 / 249) | **70.0%** (14 / 20) |
| `payment.internal.strategy` | **96.2%** (25 / 26) | **98.4%** (121 / 123) | **92.9%** (13 / 14) |
| `notification.internal` | **98.5%** (67 / 68) | **98.0%** (243 / 248) | **50.0%** (3 / 6) |
| `common.exception` | **75.7%** (28 / 37) | **72.3%** (136 / 188) | **62.5%** (5 / 8) |

---

## Tech Stack & Running Locally

- **Runtime**: Java 21, Spring Boot 4.1.1 (`spring-boot-starter-webmvc`, Jackson 3), Spring Modulith 2.1.1, Spring Data JPA, Spring Data Redis
- **Database & Migrations**: PostgreSQL 17, Flyway, Redis 7
- **Testing**: JUnit 5, Mockito, AssertJ, Testcontainers (`postgres:17-alpine`, `redis:7-alpine`), Awaitility, JaCoCo

### Quick Start
```bash
# 1. Start PostgreSQL 17 and Redis 7
docker compose up -d

# 2. Run the application with sample flight seed data (dev profile)
./gradlew bootRun --args='--spring.profiles.active=dev'

# 3. Run unit & Spring Modulith boundary verification tests (no Docker required)
./gradlew test

# 4. Run Testcontainers integration tests (requires Docker)
./gradlew integrationTest

# 5. Generate combined JaCoCo report and verify coverage threshold
./gradlew jacocoAggregatedReport jacocoTestCoverageVerification
```
