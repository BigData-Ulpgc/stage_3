# 2026-12-11T19-52-05Z_A_fault-one-node_r1

4193 requests, 9 without a right answer. 9 interruptions, 0.45 s in all.

| Phase | From (UTC) | Seconds | Right | Not right | Mean ms | p95 ms | Max ms | Answered by |
|---|---|---|---|---|---|---|---|---|
| baseline | 19:52:05.696 | 30.0 | 592 | 0 | 1.6 | 2.5 | 29.5 | frontend-1 297, frontend-2 295 |
| fault b2 worker kill for 60s | 19:52:35.720 | 60.1 | 1194 | 9 stale | 2.0 | 4.0 | 29.0 | frontend-1 601, frontend-2 602 |
| restored b2 worker after kill | 19:53:35.847 | 119.9 | 2398 | 0 | 1.8 | 3.5 | 4.7 | frontend-1 1201, frontend-2 1197 |

## Interruptions

| From (UTC) | Seconds | Requests | What | Phase |
|---|---|---|---|---|
| 19:52:54.083 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:52:54.183 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:52:54.283 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:52:54.383 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:53:25.983 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:53:26.083 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:53:26.183 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:53:26.283 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |
| 19:53:26.383 | 0.05 | 1 | 1 stale | fault b2 worker kill for 60s |

## Routing

| Time (UTC) | Instance | Change |
|---|---|---|
| 19:52:05.736 | search-frontend-1 | gateway: in |
| 19:52:05.737 | search-frontend-2 | gateway: in |
| 19:52:05.737 | search-frontend-1 | Consul: absent → passing |
| 19:52:05.737 | search-frontend-2 | Consul: absent → passing |
