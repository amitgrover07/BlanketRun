# Blanket Run — Build Log

Running record of what has been built, verified, and deferred. One entry per task.

## Slice A — Runs & Claims consistency core

### 2026-12-17 — Task 1: Maven skeleton
- Created Maven parent + `common-java` + `runs` modules.
- Maven wrapper: jar-based `mvnw` (v3.3.2). The `only-script` variant 404'd for this tag, and the jar did not self-download under git-bash, so `maven-wrapper.jar` is fetched from Maven Central and **committed** for reproducibility (removed from .gitignore).
- Verified: `./mvnw -q validate` → exit 0 (Maven 3.9.9 downloaded by wrapper).
- Deferred: nothing new.
