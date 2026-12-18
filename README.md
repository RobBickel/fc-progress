# fc-progress

Per-viewer watch progress (fc-contracts `openapi/progress.yaml`; architecture §4 and §6.1c in the hub): where a viewer
stopped, so they can resume, and which episode of a series to play next. It records what the viewer did; it never
recommends, and it isn't built from (or used for) QoE, royalties or ads.

- **Identity (decision 005):** until viewer accounts exist, the device is the account. `POST /v1/devices` returns a
  token signed with HMAC-SHA256 naming a random account id; nothing else about the viewer or the device is stored.
  Registration is unauthenticated, so it's limited per address.
- **Saves:** clients `PUT /v1/progress/{titleId}` every 30 s of playback, on pause and on exit; last write wins. 95 %
  watched counts as finished.
- **Resume rule (clients):** resume when the saved point is past 10 s and the title isn't finished, else start at 0.
- **Next episode:** the most recently watched episode of the series decides: unfinished resumes, finished moves to the
  next released one (in the catalog's order, specials last), the latest one finished is `caught_up`.
- **Deletion:** `DELETE /v1/progress` removes the viewer's whole history.

```sh
./gradlew buildFatJar
PROGRESS_ENV=dev java -jar build/libs/fc-progress-all.jar     # :8096, in-memory, dev token secret
```
| Variable | Default | |
|---|---|---|
| `PROGRESS_TOKEN_SECRET` | dev value in `PROGRESS_ENV=dev` only | HMAC key for device tokens (32+ characters) |
| `PROGRESS_DB_URL`, `_USER`, `_PASSWORD` | in-memory in dev | Postgres |
| `PROGRESS_CATALOG_URL` | `http://localhost:8097` | fc-catalog's read API, for episode order |
| `PROGRESS_REGISTRATIONS_PER_MINUTE` | 10 | Per address |
