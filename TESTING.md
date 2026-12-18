# Testing fc-progress

| Layer | Command | What it covers | Gates |
|---|---|---|---|
| Unit | `./gradlew test` | Tokens (issue, verify, tampering, foreign secret); the next-episode rule (first, resume, next across seasons, most recent decides, caught up, specials) | PR |
| Integration | `./gradlew test` | The store against Postgres (Testcontainers) and in memory (last write wins, finished, most recent of a set, per-account delete); the API in the Ktor test host (registration, auth, validation, next, delete, rate limit) | PR |
| Contract | Newman, `postman/fc-progress.postman_collection.json` | `fc-contracts` `openapi/progress.yaml` against the running jar | PR |
| E2E | in `fc-roku`: `npm run e2e:progress` | On a Roku TV: save, Back, resume from the service after a fresh launch, start over, a series deep link resumes the half-watched episode | Release |
| Load | `k6 run load/progress.js` | Devices register once, then save and read back; p99 save < 100 ms, < 1 % errors | PR (smoke), nightly |
