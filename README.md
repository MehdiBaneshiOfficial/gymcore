# GYM ECOSYSTEM — پلتفرم جامع و هوشمند مدیریت باشگاه‌های ورزشی

Multi-Tenant Fitness Management Platform for the Iranian market.
Windows Desktop (management) + Android (all roles) + central Kotlin backend.

**This README is the single source of truth for project status.** No other design/architecture docs are maintained. Read this file top-to-bottom before continuing development.

CI: build + all tests run on every push via GitHub Actions (`.github/workflows/ci.yml`, JDK 21 temurin + Gradle wrapper 8.9).

---

## 1. Vision

A multi-tenant platform where gyms register, get their own panel, and run their entire business (members, memberships, fees, coaches, staff, shifts, classes, bookings, buffet/store, inventory, finance, multi-branch, communication). Athletes discover gyms, register online, pay, book coaches, get workout/nutrition plans, buy products and manage everything from the Android app. Digitize the gym industry end-to-end with a real commercial-grade product — not a demo.

## 2. Product Components

| Component | Tech | Audience | Status |
|---|---|---|---|
| `backend` | Kotlin + Ktor (JVM), Exposed ORM, H2 (dev) / PostgreSQL (prod), Flyway migrations | all clients | 🟢 Phase 2 done (11 tests) + fat JAR via CI |
| `shared` | Pure Kotlin (JVM/Android/Desktop common: money, fee calc, Jalali dates, domain rules + tests) | all | 🟢 done (17 tests) |
| `client` | Typed API client (ktor-client + kotlinx-serialization DTOs), shared by all UIs | desktop + android | 🟢 done (contract test) |
| `desktop` | Compose Desktop (login + manager dashboard shell) | manager / reception / staff | 🟢 MVP; CI builds zip distribution |
| `android` | Compose Material3 (member app: discover gyms, OTP login, memberships) | all roles | 🟢 MVP; CI builds debug APK (needs Android SDK, CI-only) |

## 3. Roles (RBAC, enforced server-side)

- **Member (ورزشکار)** — subscriptions, QR entry, coach booking, plans, progress, purchases, gamification.
- **Trainer (مربی)** — profile, calendar, students, workout/nutrition plans, templates, income.
- **Gym Manager (مدیر باشگاه)** — dashboard, members, plans, finance, staff, coaches, classes, branches, comms.
- **Receptionist (منشی)** — fast registration, check-in/out, renew, sell, receipts, bookings.
- **Store Manager (بوفه/فروشگاه)** — products, inventory, orders, sales reports.
- **Nutritionist (متخصص تغذیه)** — nutrition plans, consultations.
- **Platform Super Admin (سوپر ادمین)** — gyms approval, users, platform fee settings, settlements, tickets, feature flags, platform revenue.

Super Admin and Gym Manager are fully independent permission trees.

## 4. Key Technical Decisions (and why)

| Decision | Reason |
|---|---|
| Kotlin everywhere (KMP-style shared module, Ktor backend) | One language per master prompt; `shared` holds pure business logic (fee rules, Jalali, money) reused by backend, desktop and Android. |
| Backend: **Ktor + Exposed + Flyway** | Lightweight, idiomatic Kotlin, multi-tenant row-level isolation (`tenant_id` on every gym-scoped table + enforced in repository layer), SQL migrations for auditable schema evolution. No heavy framework tax. |
| Money as **`long` Tomans** (no floats) | Rule 6/11: exact financial arithmetic; scale via `BigDecimal` only in aggregation; fees computed in `shared` and re-computed server-side. |
| Platform fee **added on top** of gym tuition (default 5%), never deducted | Business model per §6; `PlatformFeePolicy` module supports global default, per-gym override, per-service rates, first-registration vs renewal, min/max caps, campaigns, disable per gym. Invoice shows tuition + fee lines separately. |
| Auth: phone + SMS OTP, JWT access/refresh, server-side sessions | Iran-first; providers swappable behind `SmsProvider`/`PaymentProvider` interfaces (no API keys in code). |
| Row-level tenant isolation + audit log + idempotency keys on money ops | Multi-tenant security (§10) and financial auditability (§14.6/17/18). |
| Feature Flags table from day one | Pilot with one gym, toggle experimental features per gym. |
| Software subscription monetization `Disabled` by default; plan tables already exist | §6: enable later without re-architecting. |
| Jalali (Shamsi) dates in `shared` (holiday-agnostic conversion, ICU-free) | Iran calendar requirement, testable on JVM. |
| Dev DB: H2 (file mode); prod: PostgreSQL | Zero-setup dev/test; same Flyway SQL (H2 PostgreSQL-compat mode). |
| Android module excluded from server CI build by default | No Android SDK in this environment; module compiles in a normal dev setup with SDK. |

## 5. Module Layout

```
gym-ecosystem/
├── README.md                ← this file (update after every stage)
├── settings.gradle.kts
├── build.gradle.kts         ← root, shared config
├── shared/                  ← pure Kotlin: money, PlatformFeePolicy, Jalali, domain rules, unit tests
│   └── src/{main,test}/kotlin/ir/gymecosystem/shared/...
├── backend/                 ← Ktor server: auth, RBAC, tenants, members, plans, memberships, fees, ledger, attendance
│   └── src/main/resources/db/migration/  ← Flyway SQL migrations (V1__, V2__, ...)
├── desktop/                 ← Compose Desktop (Windows) — operation-centric UI (later stage)
└── android/                 ← Compose Android, role-based (later stage; needs local SDK)
```

## 6. Current Development Status

### Completed
- [x] Toolchain: Gradle 8.9 (`/home/z/tools/gradle-8.9`), JDK 21, Kotlin 2.0.21.
- [x] Multi-module Gradle scaffold (`shared`, `backend` active; `desktop`, `android` deferred).
- [x] **shared module (17/17 tests green)**: `Money` (long Tomans), `PlatformFeePolicy` + `FeeBreakdown` (fee added on top of tuition, gym override %, disable flag, min/max caps, campaign discount with clamp, audit invariant payable == tuition + fee), `JalaliDate`/`GregorianDate` (33-year-cycle Solar Hijri model, verified against jdatetime over multi-year sweeps incl. leap years 1399/1403/1408), `IranPhone` normalization, `NationalCode` checksum.
- [x] **backend V1 Flyway migration**: users, otp_codes, sessions, roles/permissions, gyms, branches, gym_staff, membership_plans, members, memberships, membership_sessions, attendance, payments (idempotency_key UNIQUE), append-only ledger_entries, settlements, platform_settings (seeded: fee 5%, software monetization disabled), software_plans, feature_flags, audit_logs. H2-compatible (`GENERATED BY DEFAULT AS IDENTITY`; reserved words `key`/`value` avoided).
- [x] **backend Ktor app (7/7 integration tests green)**:
  - `POST /api/auth/otp/request` + `/verify` — phone OTP (hashed, 2-min expiry, 3 attempts), JWT access token (uid/roles/gym claims), auto user creation.
  - `GET /api/gyms` — public approved-gym discovery. `GET /api/gyms/{id}/plans`.
  - `POST /api/gyms/{id}/memberships/purchase` — MEMBER-only, gym-scope enforced; server-side fee resolution (platform default + gym override + disabled flag); payment + membership rows; balanced double-entry ledger lines (CASH/GATEWAY debit = GYM_REVENUE + PLATFORM_FEE_REVENUE credits; platform book separate via gym_id NULL); idempotency via unique key; audit log entry.
  - `POST /api/gyms/{id}/checkin` — RECEPTIONIST/GYM_MANAGER-only; QR token lookup; rules: blocked / no active membership / expired / no sessions left / outside allowed hours / double check-in; consumes session credit + logs attendance + membership_sessions.
- [x] RBAC: roles resolved from gym_staff + members + gym ownership; member role additive with staff roles (one person can be member AND receptionist).
- [x] **backend Phase 2 (backend 11/11 integration tests green)**:
  - `POST /api/gyms/register` — any authenticated user; slug validation, phone validation, unique slug (409), gym starts `PENDING`, owner auto-added as GYM_MANAGER staff; audited.
  - `GET /api/admin/gyms?status=` (PLATFORM_ADMIN) + `POST /api/admin/gyms/{id}/decision` (APPROVED/REJECTED/SUSPENDED); approved gym appears in public catalog; non-admin gets 403.
  - Branches: `POST`/`GET /api/gyms/{id}/branches` (manager; reception read), `DELETE` soft-deactivates (`is_active=FALSE`) so historical attendance keeps its reference.
  - Plans: `POST`/`PATCH /api/gyms/{id}/plans(/{planId})` — manager-only, full validation (title/price/days/sessions/`HH:MM-HH:MM` hours), partial update with `COALESCE`, deactivation hides from public plan list; all mutations audited.
  - Member self-service: `GET /api/me/memberships` (status, daysLeft, sessionsLeft computed server-side), `POST /api/me/qr/rotate` (rotates token so a leaked QR dies immediately; old QR rejected at the gate, new one accepted).
  - Manager dashboard (read-only aggregates, GYM_MANAGER-only + gym scope): `GET /api/gyms/{id}/dashboard` (members, active/expired memberships, today's check-ins, members currently inside, lifetime tuition/fee/total), `GET .../dashboard/revenue?days=N` (daily PAID revenue series, chart-ready, H2-compatible date binding), `GET .../dashboard/top-plans` (best-selling plans).
- [x] **client module (1 contract test green)**: `GymApiClient` — typed API over ktor-client (engine injectable; Apache default for restricted networks), kotlinx-serialization DTOs, token injection via `setToken`; contract test drives the real routing stack via Ktor test-host (login -> dashboard -> plans -> catalog round-trip with real serialization).
- [x] **desktop app (compiles; CI builds zip)**: Compose Desktop — phone OTP login screen + manager shell with gym selector and live stat cards (members / active memberships / today check-ins / inside now / lifetime revenue) consuming `GymApiClient` at `http://127.0.0.1:8080`.
- [x] **android app (CI builds debug APK)**: Compose Material3 member app — OTP login, gym discovery list, my-memberships view (days/sessions left). Uses `10.0.2.2` host loopback for the emulator. Android SDK is required (not available in the dev sandbox); the CI `android` job builds the APK and uploads it as artifact.

### Verified test invariants (never regress)
- 2,000,000 T tuition → 100,000 T fee (5% on top) → 2,100,000 T payable; ledger DEBITS == CREDITS per payment; idempotent purchase returns same paymentId; member of gym A is 403 on gym B purchase; session-limited plan refuses the N+1th check-in.

### Remaining (roadmap)
- Phase 3: trainer environment, workout/nutrition plans, classes/bookings, messaging; refresh-token sessions; desktop receptionist check-in console (scan member QR).
- Phase 4: store/buffet/inventory/orders, advanced finance, gamification.
- Phase 5: AI/analytics modules behind feature flags.
- Phase 6–7: pilot with a real gym, hardening.
- Desktop (Compose) + Android UIs consume the same REST API; start after backend Phase 1/2 stabilizes.

## 7. How to Run / Test

```bash
# toolchain (this sandbox)
export PATH=/home/z/tools/gradle-8.9/bin:$PATH

# from repo root (gym-ecosystem/)
gradle :shared:test          # pure-logic unit tests (money, fees, Jalali, validation)
gradle :backend:test        # backend tests
gradle :backend:run         # start API (H2 dev DB, port 8080)
```

`backend` config via env vars (no secrets in code): `GYMEC_DB_URL`, `GYMEC_DB_USER`, `GYMEC_DB_PASS`, `GYMEC_JWT_SECRET`, `GYMEC_SMS_PROVIDER` (`console` provider logs OTPs in dev).

## 8. Testing Strategy

- `shared`: exhaustive unit tests for every money/fee/date rule — the financial core must never regress.
- `backend`: integration tests per endpoint (auth flow, tenant isolation, membership purchase + fee ledger).
- Every module is tested before being marked complete in this README. Nothing is marked done from memory — verify code.

## 9. Known Issues / Constraints

- No Android SDK in the current sandbox → `android` module can't be compiled here yet; sources will be provided and compiled in a full dev environment.
- SMS + payment gateway providers are behind interfaces; only a dev `console` SMS provider exists (real Iranian gateway keys are injected via env, never committed).
- Compose Desktop build needs a bigger dependency download; scheduled after backend Phase 1 is stable.

## 10. Next Session Instructions

1. Read this README, then `git log --oneline -10` and `find backend/src shared/src -name "*.kt"`.
2. Continue at: **gym registration + platform-admin approval flow** (endpoints + tests), then branches CRUD, then QR token issuance (`GET /api/me/memberships` + member QR view).
3. Testing workflow: `export PATH=/home/z/tools/gradle-8.9/bin:$PATH && gradle :shared:test :backend:test` — all must stay green before any commit.
4. After each stage: update §6 here with real status, then commit.
