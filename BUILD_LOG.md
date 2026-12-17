# Blanket Run — Build Log

Running record of what has been built, verified, and deferred. One entry per task.

## Slice A — Runs & Claims consistency core

### 2026-12-17 — Task 1: Maven skeleton
- Created Maven parent + `common-java` + `runs` modules.
- Maven wrapper: jar-based `mvnw` (v3.3.2). The `only-script` variant 404'd for this tag, and the jar did not self-download under git-bash, so `maven-wrapper.jar` is fetched from Maven Central and **committed** for reproducibility (removed from .gitignore).
- Verified: `./mvnw -q validate` → exit 0 (Maven 3.9.9 downloaded by wrapper).
- Deferred: nothing new.

### 2026-12-17 — Task 2: common-java utilities
- Built `Av`, `Ulid` (26-char Crockford base32), `PickupCode` (4-digit + salted SHA-256 hash), `ApiError`.
- Verified: `./mvnw -pl common-java test` → PickupCodeTest 2/2, UlidTest 1/1, all green.
- Deferred: nothing new.

### 2026-12-17 — Task 3: Runs keys + conflict mapper
- Built `RunsKeys` (ALLOC#/PLEDGE#/VOL#/RUN# composite keys) and `ConflictMapper` (cancellation-reason index → BUNDLE_TAKEN/NEED_FILLED/CLAIM_LIMIT_REACHED/DUPLICATE_RUN/CONFLICT).
- Verified: ConflictMapperTest 2/2, RunsKeysTest 1/1 green. Note: `-am -Dtest=...` requires `-Dsurefire.failIfNoSpecifiedTests=false` (filter also hits common-java which has no matching test).
- Deferred: nothing new.
