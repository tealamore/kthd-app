# KTHD Developer Guidelines & Testing Policy

This document outlines the testing policy, architecture guidelines, and test execution procedures for the KTHD project.

---

## Mandate for All New Code

> **IMPORTANT MANDATE FOR AGENTS & DEVELOPERS**:  
> Whenever new features, components, services, database models, or API endpoints are added or modified in this repository, **you MUST provide both Unit Tests and Integration Tests** whenever possible to maintain high test coverage and prevent regressions.

---

## Testing Policy & Standards

### 1. Unit Tests (`app/src/test/java/com/tealamore/kthd/`)
* **Coverage Scope**: Individual ViewModels, Fragments, DAO helpers, utility classes, and business logic.
* **Target Execution Time**: Under 5 seconds for the entire local suite.
* **Frameworks**: JUnit 4, Robolectric (`@Config(sdk = [34])`), Kotlin Coroutines Test (`runTest`, `UnconfinedTestDispatcher`).

* **Bandit math** (`bandit/BanditMathTest`): must keep reproducing the worked example in `CONTRACT.md`. If the contract's math changes, update the example there and the test together, so the phone and backend stay in step.

### 2. Integration Tests (`app/src/test/java/com/tealamore/kthd/integration/`)
* **Coverage Scope**: Multi-component data flows across Room DB -> ViewModel -> Reactive Flows -> Services -> ApiClient.
* **Scenarios Covered**:
  - `TaskLifecycleIntegrationTest`: Full task lifecycle (`insert` -> `getActiveTaskFlow` -> `update` to COMPLETED -> `getCompletedTasks`).
  - `ResilientBanditIntegrationTest`: Online decision -> backend goes down -> local Thompson sampling decision and reward learned on the phone -> backend returns -> offline observations and local bandit copies synced, failures reported through the queue.
  - `ConsentNavigationIntegrationTest`: Consent state persistence -> Device ID retrieval -> Navigation guard behavior.
  - `OfflineConsentIntegrationTest`: Consent queued while offline -> persisted in Room -> sent and marked SYNCED once back online.
  - `BanditPersistenceIntegrationTest`: Local bandits, unsynced observations and an in-progress reward window survive the app process dying (database closed and reopened); the window is finished from usage history afterwards.
  - `ParticipantDataDeletionIntegrationTest`: "Delete My Data" -> consent withdrawn, collection stopped, local data, local bandit copies and queued requests wiped -> deletion sent before any re-consent.

### 3. Continuous Integration (`.github/workflows/android_tests.yml`)
* **Automated Workflow**: Executes `./gradlew app:testDebugUnitTest` on every push and pull request.
* **Java Toolchain**: Enforces JDK 17 (`JavaLanguageVersion.of(17)`).

---

## Running Tests

To run the full unit and integration test suite locally via Gradle:

```bash
./gradlew app:testDebugUnitTest
```

---

## Before releasing to participants

> **Database migrations must be in place before the first release to participants.**

`AppDatabase` currently uses `fallbackToDestructiveMigration(true)`: whenever the schema version changes, Room deletes the whole database. That is convenient while developing, but in the study it would silently erase, on every app update that touches the schema:

* the local copies of the bandits (offline decisions fall back to 50/50 until the next sync),
* observations not yet synced to the backend (decisions and rewards made offline are lost from the study log and never learned from),
* reward windows in progress, and queued consent, deletion and error requests.

Before the first release:

1. Set `exportSchema = true` on `@Database` and add the schema directory to the build (`ksp { arg("room.schemaLocation", "$projectDir/schemas") }`), and commit the exported schema JSON. This becomes the baseline every later migration starts from.
2. Remove `.fallbackToDestructiveMigration(true)` from `AppDatabase.getDatabase`.
3. From then on, every schema change bumps the version **and** ships a `Migration` (or a Room `@AutoMigration`), registered with `.addMigrations(...)`.
4. Add a migration test (`androidx.room:room-testing`, `MigrationTestHelper`) that creates the database at each released version, fills it with representative rows (an unsynced observation, a stored bandit snapshot, an in-progress reward window, a queued request), migrates it to the latest version and checks nothing was lost.
5. Before each release, run the app's current production version on a device, go offline, make a few decisions, then install the new version over it and confirm the offline observations are still synced.
