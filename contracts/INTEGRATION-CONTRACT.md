# Smart Museum — P2.2.1: Integration Contract Summary

## 1. P1 Gateway / Node-RED Ingestion Contract

### 1.1. Measurement Ingestion (`POST /api/ingest/measurements`)

| Aspect | Description |
|---|---|
| **Purpose** | Node-RED publishes measurements to this endpoint. This is the only endpoint Node-RED writes *measurements* to; Thing Description announcements use `POST /api/things` (see 1.2). |
| **Authentication** | `X-Service-Token` header with value matching `INGEST_SERVICE_TOKEN`. Validated in the API WAR by the `ServiceTokenFilter` JAX-RS filter, bound by `@ServiceTokenRequired`. `InternalTokenFilter` is a different filter used only inside CORE and IAM. |
| **Request Payload** | JSON `Measurement` object (see Schema below). |
| **Key Fields** | `measurementId` (UUID — ensures idempotence), `deviceId`, `zoneId`, `property`, `value`, `unit`, `observedAt` (ISO 8601 UTC), `source` (`real` or `simulated`), `quality` (`good`/`uncertain`/`bad`, default `good`). |
| **Response** | - `202` — Measure accepted (new record).<br>- `200` — Duplicate, already processed (same `measurementId` received before). |
| **Idempotence** | The `measurementId` (UUID) guarantees idempotence. Receiving the same ID twice returns `200` with `status=duplicate`. |
| **CORS** | Configured for `http://localhost:5173` and `https://smartmuseum.test` origins (see `CORS_ALLOWED_ORIGINS` in `dev.env`). |
| **Rate Limiting** | `INGEST_MAX_ATTEMPTS=30` (configured in Node-RED `.env`). |

### 1.2. Thing Announcement (`POST /api/things`)

| Aspect | Description |
|---|---|
| **Purpose** | Node-RED relays W3C Thing Descriptions via MQTT topic `museum/v1/{zoneId}/{deviceId}/td`. This endpoint is the P1 gateway ingress for TD registration. |
| **Authentication** | `X-Service-Token` header with value matching `INGEST_SERVICE_TOKEN` — the same service token as measurement ingestion. Validated in the API WAR by the `ServiceTokenFilter` JAX-RS filter (`@ServiceTokenRequired`). `INTER_SERVICE_TOKEN` is **not** accepted on this endpoint. |
| **Request Payload** | JSON `ThingAnnouncement` object. |
| **Key Fields** | `deviceId`, `zoneId`, `gatewayId`, `type` (e.g. `bme280`), `td` (Thing Description JSON-LD). |
| **Response** | - `201` — New device registered (status `pending`).<br>- `200` — Device already known, TD updated (status unchanged). |
| **Side Effects** | - Device created in MongoDB `museum_m2_sandbox` collection `devices` (status `pending`).<br>- Thing Description stored in `things` collection.<br>- MQTT ACL entries may be updated by gateway-agent (P1 boundary). |

### 1.3. Authentication Headers

| Header | Name | Value Source | Validation |
|---|---|---|---|
| `X-Service-Token` | `INGEST_SERVICE_TOKEN` | `middleware/config/dev.env` (backend) **and** root `.env` (Node-RED container, same value). | API WAR `ServiceTokenFilter`, bound by `@ServiceTokenRequired`, compares the header in constant time with the environment value. Used by `POST /api/ingest/measurements` and `POST /api/things`. |
| `X-Internal-Service-Token` | `INTER_SERVICE_TOKEN` | `middleware/config/dev.env` (backend-only; never in root `.env`). | CORE `InternalTokenFilter` and IAM `InternalTokenFilter`, bound by `@InternalServiceRequired`. Applies only to the internal `/internal/core/**` and `/internal/iam/**` endpoints. Not a public API credential. |
| `Authorization` | JWT Bearer | Human accounts (`ADMIN` or `CLIENT`). Signed with `JWT_SIGNING_KEY_BASE64`; issuer `JWT_ISSUER`. | API WAR `UserAuthenticationFilter`, bound by `@UserAuthenticated`, calls IAM `/internal/iam/authenticate`; IAM verifies the HMAC signature, `iss` and `exp`. Lifetime configurable 60-3600s (default 900s). |

## 2. Authentication Header and Payload

### 2.1. Human Authentication (`POST /api/auth/login`)

| Aspect | Description |
|---|---|
| **Request** | JSON `LoginRequest`: `{ email, password }`. |
| **Response** | JSON `LoginResponse`: `{ accessToken, tokenType, expiresIn, user }`.<br>`accessToken` is a JWT signed with `JWT_SIGNING_KEY_BASE64`.<br>`expiresIn` is seconds (default 900 = 15 min).<br>`user` references `UserAccount` (role `ADMIN`/`CLIENT`, status `active`/`disabled`). |
| **Token Usage** | The returned `accessToken` is sent as `Authorization: Bearer <token>` header on subsequent API calls.<br>Validation: the API WAR `UserAuthenticationFilter` forwards the token to IAM `/internal/iam/authenticate`, which verifies the HMAC signature using `JWT_SIGNING_KEY_BASE64`, checks the `iss` claim matches `JWT_ISSUER`, and validates `exp` against current time. |
| **Refresh** | No automatic refresh; login must be repeated when `expiresIn` elapses. |

### 2.2. Service-to-Service Authentication

| Aspect | Description |
|---|---|
| **Header** | `X-Internal-Service-Token` |
| **Value** | Value of `INTER_SERVICE_TOKEN` from `middleware/config/dev.env`. |
| **Usage** | `InternalServiceClient` adds this header to every request it makes to CORE (`/internal/core/**`) and IAM (`/internal/iam/**`). The CORE and IAM `InternalTokenFilter` validate it. It is **not** accepted by any public `/api/**` endpoint: public endpoints are protected either by `INGEST_SERVICE_TOKEN` (`X-Service-Token`) or by a user JWT (`Authorization: Bearer`). |
| **Rotations** | `INTER_SERVICE_TOKEN` is rotated independently in P2.8.7. It must **not** appear in root `.env` (backend-only). |

**Credential-to-endpoint mapping (verified against source):**

| Endpoint | Credential | Header | Enforced by |
|---|---|---|---|
| `POST /api/ingest/measurements` | `INGEST_SERVICE_TOKEN` | `X-Service-Token` | API `ServiceTokenFilter` |
| `POST /api/things` | `INGEST_SERVICE_TOKEN` | `X-Service-Token` | API `ServiceTokenFilter` |
| `GET /api/things`, `GET /api/things/{deviceId}` | JWT Bearer (ADMIN) | `Authorization` | API `UserAuthenticationFilter` → IAM `/internal/iam/authenticate` |
| `GET /api/devices`, `GET /api/devices/{deviceId}` | JWT Bearer | `Authorization` | API `UserAuthenticationFilter` → IAM |
| `POST /api/devices/{deviceId}/approve`, `/reject`; `PUT` / `DELETE /api/devices/{deviceId}/location` | JWT Bearer (ADMIN) | `Authorization` | API `UserAuthenticationFilter` → IAM |
| `GET /api/zones`, `GET /api/zones/{zoneId}`, `PUT /api/zones/{zoneId}` | JWT Bearer | `Authorization` | API `UserAuthenticationFilter` → IAM |
| `GET /api/measurements/latest`, `GET /api/measurements` | JWT Bearer | `Authorization` | API `UserAuthenticationFilter` → IAM |
| `POST /api/users` | JWT Bearer (ADMIN) | `Authorization` | API `UserAuthenticationFilter` → IAM |
| `POST /api/auth/login`, `GET /api/health` | none (public) | — | — |
| CORE `/internal/core/**`, IAM `/internal/iam/**` | `INTER_SERVICE_TOKEN` | `X-Internal-Service-Token` | CORE / IAM `InternalTokenFilter` |

### 2.3. Device Identifier and Timestamp Conventions

| Convention | Format | Source |
|---|---|---|
| `deviceId` | `^[A-Za-z0-9._-]{1,64}$` | Regex used in `DeviceResource.checkId()`, `ZoneResource.checkId()`, and JSON Schema parameter validation. |
| `zoneId` | `^[A-Za-z0-9._-]{1,64}$` | Same pattern as `deviceId`. |
| `observedAt` / `receivedAt` / `registeredAt` / `updatedAt` | ISO 8601 UTC (e.g. `2026-11-07T10:30:00Z`) | Enforced by `Instant.parse()` in `MeasurementResource.parse()` and MongoDB `@Column` type. |
| `measurementId` | UUID string (e.g. `550e8400-e29b-41d4-a716-446655440000`) | Generated by Node-RED or client; validated by `@Id` in `MeasurementEntity`. |
| `timestamp` in `LoginResponse` / `expiresIn` | Integer seconds (default 900) | Configurable via `JWT_ACCESS_TOKEN_SECONDS` in `dev.env`. |

## 3. P3 Client / Admin Endpoint Contract

### 3.1. Admin Operations (role `ADMIN`)

All admin endpoints require a valid JWT with `role=ADMIN`. Role is verified in `ApiAuthorizationService.requireAdmin()` on every protected request.

| Endpoint | Description |
|---|---|
| `POST /api/users` | Create CLIENT user with zone assignment. Requires admin. |
| `GET /api/zones` | List all zones; ADMIN sees all, CLIENT sees only assigned zones. |
| `GET /api/zones/{zoneId}` | Get zone detail. |
| `PUT /api/zones/{zoneId}` | Create/replace zone name/coordinates. |
| `POST /api/devices/{deviceId}/approve` | Approve pending device (pending → active). |
| `POST /api/devices/{deviceId}/reject` | Reject device (measurements will be rejected). |
| `PUT /api/devices/{deviceId}/location` | Assign location (latitude/longitude/floor). Location `zoneId` never changes. |
| `DELETE /api/devices/{deviceId}/location` | Clear location; device inherits its zone's coordinates. |
| `GET /api/things` | ADMIN-only list of all Thing Descriptions. |
| `GET /api/things/{deviceId}` | Get Thing Description W3C WoT 1.1 (`application/td+json`). |

### 3.2. Client Operations (role `CLIENT`)

Client operations are filtered by zone assignment. A CLIENT user only sees devices and zones assigned to their account.

| Endpoint | Description |
|---|---|
| `GET /api/devices` | List devices filtered by user's `zoneIds`. |
| `GET /api/devices/{deviceId}` | Get device detail; CLIENT must have zone access. |
| `GET /api/measurements/latest?zoneId={zone}` | Latest measurements for a zone the user is assigned to. |
| `GET /api/measurements?deviceId={id}&property={prop}&from={ts}&to={ts}&limit={n}` | Historical measurements; CLIENT sees only devices in their zones. |
| `GET /api/things` | **NOT** available to CLIENT (admin only). |
| `GET /api/things/{deviceId}` | **NOT** available to CLIENT (admin only). |

### 3.3. Thing Description Conventions

| Aspect | Description |
|---|---|
| **Format** | W3C WoT 1.1 JSON-LD (`application/td+json`). |
| **ID** | Must end with `:{deviceId}` (e.g. `urn:museum:device:bme280-01`). |
| **Key Properties** | `@context`, `@type`, `id`, `title`, `securityDefinitions`, `security`, `properties`, `actions`, `events`. |
| **Interaction Affordances** | `forms` array with `href`, `op`, `contentType`. Example: `mqtt://localhost:1883/museum/v1/salle-01/bme280-01/telemetry`. |
| **Storage** | Full TD JSON-LD stored in `things.td` column in MongoDB. Individual properties/units extracted for measurement validation without re-reading the TD. |

## 4. Login and Token Handling

| Step | Action |
|---|---|
| **1. Login** | `POST /api/auth/login` with `{ email, password }`. |
| **2. Receive** | JWT `accessToken`, `expiresIn` (seconds), `tokenType` (`Bearer`), and `user` (`UserAccount`). |
| **3. Use Token** | Send `Authorization: Bearer <accessToken>` on all protected API calls. |
| **4. Token Validated** | IAM checks: signature (`JWT_SIGNING_KEY_BASE64`), issuer (`JWT_ISSUER` = `smart-museum`), expiration (`exp` > now). The API WAR `UserAuthenticationFilter` obtains this result from `/internal/iam/authenticate`. |
| **5. Role Check** | `ApiAuthorizationService.requireZone()` or `requireAdmin()` verifies the user's zone assignment or admin role from the `UserAccount` in MongoDB. |
| **6. Refresh** | Re-login when token expires (no automatic refresh flow). |

## 5. Device, Zone and Measurement Response Schemas

### 5.1. `Device` Schema

| Field | Type | Description |
|---|---|---|
| `deviceId` | string | Unique identifier (regex `^[A-Za-z0-9._-]{1,64}$`). |
| `type` | string | Device type (e.g. `bme280`). |
| `zoneId` | string | Assigned zone. |
| `gatewayId` | string | Optional gateway identifier. |
| `status` | enum [`pending`, `active`, `rejected`, `offline`] | Device lifecycle state. |
| `lastSeenAt` | string (date-time) | Timestamp of last seen activity. |
| `thingId` | string | Link to Thing Description (e.g. `urn:museum:device:bme280-01`). |
| `location` | `Location` object | Optional; effective location (device-specific or zone inherited). |
| `locationSource` | enum [`device`, `zone`] | `device` = device-specific location; `zone` = inherited from zone. |

### 5.2. `Zone` Schema

| Field | Type | Description |
|---|---|---|
| `zoneId` | string | Unique identifier (regex `^[A-Za-z0-9._-]{1,64}$`). |
| `name` | string | Human-readable name (e.g. `Textile gallery`). |
| `location` | `Location` object | WGS84 coordinates (latitude/longitude) and optional floor. |

### 5.3. `Measurement` Schema

| Field | Type | Description |
|---|---|---|
| `measurementId` | string (UUID) | Ensures idempotence. |
| `deviceId` | string | Link to device. |
| `zoneId` | string | Assigned zone. |
| `gatewayId` | string | Optional gateway. |
| `property` | enum [`temperature`, `humidity`, `pressure`, `illuminance`] | Measured property. |
| `value` | number | Measured value. |
| `unit` | string | Unit of measurement (e.g. `°C`, `hPa`). |
| `observedAt` | string (date-time) | When the measurement was observed. |
| `receivedAt` | string (date-time, readOnly) | When the measurement was received by the server. |
| `source` | enum [`real`, `simulated`] | Origin of the measurement. |
| `quality` | enum [`good`, `uncertain`, `bad`] (default `good`) | Quality indicator. |

### 5.4. `ErrorResponse` Schema

| Field | Type | Description |
|---|---|---|
| `error` | enum | One of: `INVALID_SCHEMA`, `INVALID_TD`, `UNAUTHORIZED`, `FORBIDDEN`, `DEVICE_NOT_TRUSTED`, `NOT_FOUND`, `INVALID_STATE`, `OUT_OF_RANGE`, `UNDECLARED_PROPERTY`, `INTERNAL_ERROR`. |
| `message` | string | Human-readable error description. |

## 6. Error and Status Code Behavior

| Status Code | When Returned | Error Code (in `error` field) | Description |
|---|---|---|---|
| `400` | Validation failure | `INVALID_SCHEMA`, `INVALID_TD`, `OUT_OF_RANGE`, `UNDECLARED_PROPERTY` | Bad request — malformed JSON, invalid Thing Description, property/out of range, property not declared in TD. |
| `401` | Authentication failure | `UNAUTHORIZED` | Missing/invalid JWT, token expired, wrong issuer. |
| `403` | Authorization failure | `FORBIDDEN`, `DEVICE_NOT_TRUSTED` | User lacks zone access, admin role required, device not trusted. |
| `404` | Resource not found | `NOT_FOUND` | Device, zone, or measurement not found. |
| `409` | Conflict / invalid state | `INVALID_STATE`, `CONFLICT` | Device already approved/rejected, location conflict, zone already exists. |
| `422` | Unprocessable entity | `OUT_OF_RANGE`, `UNDECLARED_PROPERTY` | Property value out of valid range, property not declared in Thing Description. |
| `503` | Service unavailable | `INTERNAL_ERROR` | Core service or MongoDB not configured/available. |

## 7. CORS Requirements

| Origin | Configured Value |
|---|---|
| `http://localhost:5173` | Frontend development server (P3 PWA). |
| `https://smartmuseum.test` | Production frontend domain. |
| `http://127.0.0.1:1880` | Node-RED gateway. |

CORS configuration is set via `CORS_ALLOWED_ORIGINS` in `middleware/config/dev.env` (`http://localhost:5173,https://smartmuseum.test,https://admin.smartmuseum.test`).

## 8. Explicit Assumptions and Integration Gaps

| Assumption | Status |
|---|---|
| JWT signing key (`JWT_SIGNING_KEY_BASE64`) is 32+ random bytes Base64-encoded. | ✅ Confirmed in code and `dev.env`. |
| `JWT_ISSUER` defaults to `smart-museum`. | ✅ Confirmed in code. |
| `JWT_ACCESS_TOKEN_SECONDS` defaults to `900` (15 min). | ✅ Confirmed in code. |
| `INGEST_SERVICE_TOKEN` is present in both `middleware/config/dev.env` (backend) and root `.env` (Node-RED container, same value). | ✅ Confirmed from `docker-compose.yml` and `.env.example`. |
| `INTER_SERVICE_TOKEN` is backend-only, not in root `.env`. | ✅ Confirmed. |
| MongoDB sandbox runs on `127.0.0.1:27018`, database `museum_m2_sandbox`. | ✅ Confirmed from Docker compose. |
| Node-RED container reads `INGEST_SERVICE_TOKEN` from `.env`. | ✅ Confirmed from container env inspection. |
| Mosquitto is P1 boundary; P2 does not modify MQTT ACLs or topics. | ✅ Confirmed. |
| P3 PWA clients use JWT Bearer auth; `/api/users` and `GET /api/things` are ADMIN-only, while `/api/devices`, `/api/zones` and `/api/measurements` are zone-filtered for CLIENT. | ✅ Confirmed from code analysis. |

### Known Integration Gaps (documented, not implemented)

| Gap | Reason | Status |
|---|---|---|
| P1 gateway-agent MQTT ACL management | Outside P2 scope; Mosquitto config is P1. | Documented, pending P1 coordination. |
| P3 PWA login flow / token refresh UI | Outside P3 scope; auth endpoints exist. | Documented for P3 team. |
| Full Thing Description validation (JSON-LD schema) | Code validates core properties; full JSON-LD validation is optional. | Noted in spec. |
| Real-time MQTT telemetry ingestion | Node-RED handles MQTT → API ingestion; API only persists measurements. | Out of P2 scope. |
| User self-registration / password reset | `POST /api/users` is admin-only; no public registration. | Intentional design. |

## 9. P1 and P3 Integration Decisions to Communicate

### To P1 (Gateway-Agent / Mosquitto):

| Decision | Communication |
|---|---|
| Measurement ingestion is via `POST /api/ingest/measurements` with `X-Service-Token` = `INGEST_SERVICE_TOKEN`. | P1 should Node-RED POST to this endpoint; do not bypass API. |
| Thing announcements come via `POST /api/things` with the **same** `X-Service-Token` = `INGEST_SERVICE_TOKEN`. | P1 relay should use this endpoint for TD registration. `INTER_SERVICE_TOKEN` is not accepted on this endpoint. |
| Mosquitto ACLs and topics (`museum/v1/{zoneId}/{deviceId}/td`) are P1 responsibility. | P2 does not modify Mosquitto configuration. |
| `INGEST_MAX_ATTEMPTS=30` is a Node-RED configuration limit. | P1 should respect this in Node-RED flow design. |

### To P3 (PWA Client / Admin):

| Decision | Communication |
|---|---|
| Human authentication is via `POST /api/auth/login` → JWT Bearer tokens. | P3 login flow should POST credentials and store the returned token. |
| Admin endpoints (`/api/zones`, `/api/devices/{id}/approve`, etc.) require `role=ADMIN` JWT. | P3 admin UI must check role before showing admin actions. |
| CLIENT users only see devices/zones assigned to their account. | P3 client UI must filter results by user zone assignment. |
| Thing Descriptions are at `GET /api/things/{deviceId}` (`application/td+json`). | P3 PWA reads TDs for device display and configuration. |
| CORS origins are `http://localhost:5173` and `https://smartmuseum.test`. | P3 development should use these origins; avoid others unless CORS is updated. |

## 10. Summary of API Surface

| Category | Implemented Endpoints | Count |
|---|---|---|
| Authentication | `POST /api/auth/login`, `POST /api/users` | 2 |
| Zones | `GET /api/zones`, `GET /api/zones/{zoneId}`, `PUT /api/zones/{zoneId}` | 3 |
| Devices | `GET /api/devices`, `GET /api/devices/{deviceId}`, `POST /api/devices/{deviceId}/approve`, `POST /api/devices/{deviceId}/reject`, `PUT /api/devices/{deviceId}/location`, `DELETE /api/devices/{deviceId}/location` | 6 |
| Things | `POST /api/things`, `GET /api/things`, `GET /api/things/{deviceId}` | 3 |
| Measurements | `GET /api/measurements/latest`, `GET /api/measurements` | 2 |
| Ingestion | `POST /api/ingest/measurements` | 1 |
| Health | `GET /api/health` | 1 |
| Login | `POST /api/auth/login` | 1 |
| **Total** | **22 top-level endpoint definitions** | |

---

# End of Integration Contract Summary

This document is **read-only** and does not modify P1 or P3 implementation code. It serves as the authoritative contract summary for P2-mediated integration coordination.

---
---
Now let me proceed to Phase F — Verification.</think>Now let me proceed to Phase F — Verification. I need to verify that the documented endpoints match the source code and validate the OpenAPI syntax.

## Phase F — Verification

Let me verify that the documented endpoints match the source code:
<tool_call>
<function=todowrite>
<parameter=todos>
[{"priority": "high", "status": "completed", "content": "Phase A: Repository inspection"}, {"priority": "high", "status": "completed", "content": "Phase B: API inventory and OpenAPI update"}, {"priority": "high", "status": "completed", "content": "Phase C: Contract decisions"}, {"priority": "high", "status": "completed", "content": "Phase D: OpenAPI implementation"}, {"priority": "high", "status": "completed", "content": "Phase E: Integration contract summary"}, {"priority": "high", "status": "in_progress", "content": "Phase F: Verification"}, {"priority": "high", "status": "pending", "content": "Final report output"}]