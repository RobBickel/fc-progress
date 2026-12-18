# fc-progress capacity

| Date | Setup | Load | Result |
|---|---|---|---|
| 2026-12-18 | One instance, Postgres 17 in Docker, M1 Max dev machine | k6, 50 devices, 60 s: each saves a position and reads it back in a loop | 476,232 requests (~7,900/s, half saves), save p99 **12.1 ms**, 0 errors |

At one save per viewer every 30 s, ~3,950 saves/s is about **119,000 concurrent viewers** per instance on this machine,
before any read caching. Live-event starts add reads (every play looks up its saved point), not saves.
