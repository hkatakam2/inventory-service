# Inventory Reservation Service

![Java 21](https://img.shields.io/badge/Java-21-orange?style=flat-square&logo=openjdk)
![Spring Boot 3.4.4](https://img.shields.io/badge/Spring%20Boot-3.4.4-6DB33F?style=flat-square&logo=springboot)
![MySQL 8.0](https://img.shields.io/badge/MySQL-8.0-4479A1?style=flat-square&logo=mysql&logoColor=white)
![Flyway](https://img.shields.io/badge/Flyway-Migrations-CC0200?style=flat-square)
![Testcontainers](https://img.shields.io/badge/Testcontainers-22%2F22%20Passed-2496ED?style=flat-square&logo=docker&logoColor=white)

A concurrency-safe **Inventory Reservation Service** built with **Java 21**, **Spring Boot 3.4.4**, **MySQL 8.0**, **Flyway**, and **Spring Kafka**. Designed for high-contention e-commerce checkout flows where overselling, deadlocks, and stale inventory holds must be eliminated.

---

## System Architecture

![Inventory Reservation Service Architecture](docs/images/architecture-overview.png)

```mermaid
flowchart LR
    Client["Client / Checkout"] --> API["REST Controllers<br/>/inventory/availability<br/>/reservations"]
    API --> Svc["Service Layer (@Transactional)<br/>ReservationService<br/>InventoryAvailabilityService"]
    Svc --> DB[("MySQL 8.0<br/>SELECT ... FOR UPDATE<br/>Covering & Expiry Indexes")]
    Worker["LeaseExpiryWorker<br/>(@Scheduled 30s batch)"] --> Svc
    Svc -.->|"@TransactionalEventListener<br/>(AFTER_COMMIT)"| Pub["ReservationEventPublisher<br/>(Kafka / Logging)"]
```

### Reservation State Machine

```mermaid
stateDiagram-v2
    [*] --> HELD: POST /reservations\n(available_qty -= qty, reserved_qty += qty)
    HELD --> CONFIRMED: POST /reservations/{id}/confirm\n(reserved_qty -= qty)
    HELD --> EXPIRED: LeaseExpiryWorker\n(reserved_qty -= qty, available_qty += qty)
    CONFIRMED --> [*]
    EXPIRED --> [*]
```

---

## Key Engineering Highlights

- **Zero Overselling Under Flash-Sale Contention**: Acquires pessimistic row locks (`SELECT ... FOR UPDATE`) on `(warehouse_id, item_id)` inside `@Transactional` boundaries, backed by MySQL `CHECK (available_qty >= 0)` and `CHECK (reserved_qty >= 0)` constraints.
- **Deadlock-Free Multi-Item Locking**: `ReservationService` canonicalizes duplicate SKUs and sorts cart items lexicographically by `itemId` using a `TreeMap` before acquiring row locks, preventing circular lock waits across concurrent carts.
- **Atomic Multi-Item Rollback**: If any SKU in a multi-item cart has insufficient stock, the entire transaction rolls back cleanly with `409 Conflict` (RFC 7807 `ProblemDetail`)—no partial holds are left behind.
- **Idempotent Lease Expiry & Race Safety**: `LeaseExpiryWorker` sweeps expired `HELD` leases every `30s` (`batch-size: 100`). Conditional `UPDATE reservations SET status = ? WHERE id = ? AND status = 'HELD'` guarantees exactly one winner between concurrent confirm and expiry threads.
- **Covering-Index Availability Optimization**: `InventoryAvailabilityService` checks up to 25 cart SKUs in a single batched `IN (...)` query backed by `idx_inventory_warehouse_item_available (warehouse_id, item_id, available_qty)` (`Using index`), cutting mean latency by **93.8%**.
- **Strict `AFTER_COMMIT` Event Publishing**: `ReservationEventListener` publishes `RESERVATION_CREATED`, `RESERVATION_CONFIRMED`, and `RESERVATION_EXPIRED` only after transaction commit, routing to Kafka (`inventory.reservation.events`) when enabled or structured logging by default.

---

## Live API Walkthrough & MySQL State

![Live API Walkthrough](docs/images/api-walkthrough.png)

### Endpoints

| Method | Path | Description | Success | Error Codes |
| :--- | :--- | :--- | :--- | :--- |
| `POST` | `/inventory/availability` | Batched availability check for up to 25 SKUs | `200 OK` | `400 Bad Request` |
| `POST` | `/reservations` | Create a multi-item `HELD` lease (default 10m TTL) | `201 Created` | `400`, `409 Conflict` |
| `GET` | `/reservations/{id}` | Fetch reservation details and current status | `200 OK` | `404 Not Found` |
| `POST` | `/reservations/{id}/confirm` | Confirm a `HELD` reservation (`HELD` → `CONFIRMED`) | `200 OK` | `404`, `409 Conflict` |

### Sample `curl` Requests

```bash
# 1. Check cart availability (single batched covering-index query)
curl -s -X POST http://localhost:8080/inventory/availability \
  -H "Content-Type: application/json" \
  -d '{
    "warehouseId": "WH-BLR-1",
    "items": [
      {"itemId": "SKU-PHONE-15", "quantity": 2},
      {"itemId": "SKU-CASE-BLK", "quantity": 3}
    ]
  }'

# 2. Create a reservation lease (returns 201 Created with status HELD)
curl -s -X POST http://localhost:8080/reservations \
  -H "Content-Type: application/json" \
  -d '{
    "userId": "user-42",
    "warehouseId": "WH-BLR-1",
    "items": [
      {"itemId": "SKU-PHONE-15", "quantity": 2},
      {"itemId": "SKU-CASE-BLK", "quantity": 3}
    ]
  }'

# 3. Confirm the reservation
curl -s -X POST http://localhost:8080/reservations/<RESERVATION_ID>/confirm
```

---

## Performance Benchmark (Slice 4)

![Performance Benchmark](docs/images/performance-benchmark.png)

Measured against **MySQL 8.0** with **5,000 inventory rows** (5 warehouses × 1,000 SKUs) for a **25-item cart** across **100 iterations** (after 20 warmup iterations):

| Strategy | Queries / Cart | Mean | P50 | P95 | P99 |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **Before:** Naive N+1 (`findByWarehouseAndItem`) | 25 | 11.23 ms | 10.84 ms | 15.38 ms | 16.91 ms |
| **After:** Batched `IN` + Covering Index | **1** | **0.69 ms** | **0.66 ms** | **0.91 ms** | **1.07 ms** |
| **Improvement** | **-96%** | **93.8% faster** | **93.9% faster** | **94.1% faster** | **93.7% faster** |

MySQL `EXPLAIN` confirms index-only scan without table lookups:
- `type`: `range`
- `key`: `idx_inventory_warehouse_item_available`
- `rows`: `25`
- `Extra`: `Using where; Using index`

---

## Integration Test Suite (Testcontainers)

![Test Suite Results](docs/images/test-suite-results.png)

All **22 integration tests** run against ephemeral `mysql:8.0` Docker containers via Testcontainers and Flyway:

| Slice | Test Class | Tests | Focus |
| :---: | :--- | :---: | :--- |
| **1** | `ReservationSlice1IntegrationTest` | 4 | Single-item reserve/confirm, insufficient stock, state & not-found guards |
| **2** | `ReservationSlice2IntegrationTest` | 5 | Multi-item carts, atomic rollback, duplicate SKU merging, deadlock safety |
| **3** | `ReservationSlice3IntegrationTest` | 4 | Scheduled lease expiry, idempotency, confirm vs. expiry concurrency race |
| **4** | `InventoryAvailabilitySlice4IntegrationTest` | 5 | 25-item batched lookup, `EXPLAIN` covering index check, N+1 vs. batched benchmark |
| **5** | `ReservationConcurrencySlice5IntegrationTest` | 4 | Flash-sale last-item contention, reverse-order multi-item deadlock stress |

---

## Database Schema & Flyway Migrations

- [`V1__init_schema.sql`](src/main/resources/db/migration/V1__init_schema.sql): `inventory`, `reservations`, and `reservation_items` tables with `CHECK` constraints (`available_qty >= 0`, `reserved_qty >= 0`, `quantity > 0`) and unique warehouse-item key.
- [`V2__add_reservation_expiry.sql`](src/main/resources/db/migration/V2__add_reservation_expiry.sql): Adds `expires_at` column and composite index `idx_reservations_status_expires_at (status, expires_at)`.
- [`V3__add_inventory_availability_covering_index.sql`](src/main/resources/db/migration/V3__add_inventory_availability_covering_index.sql): Adds covering index `idx_inventory_warehouse_item_available (warehouse_id, item_id, available_qty)`.

---

## Quick Start

### Prerequisites
- Java 21
- Maven 3.9+
- Docker (for MySQL 8.0 and Testcontainers)

### 1. Run the Full Integration Test Suite
```bash
mvn test
```

### 2. Run Locally with MySQL 8.0
```bash
# Start MySQL 8.0
docker compose up -d

# Start the Spring Boot service on http://localhost:8080
mvn spring-boot:run
```

### 3. Run the Interactive Showcase Demo
With MySQL and the Spring Boot app running, execute the self-contained demo script to seed sample SKUs and walk through every endpoint and MySQL state transition:
```bash
./docs/demo.sh
```

You can also explore requests interactively using [`docs/api-requests.http`](docs/api-requests.http).
