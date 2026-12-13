# 2026-12-11T19-44-44Z_A_fault-baseline_r1

4192 requests, 6 without a right answer. 6 interruptions, 0.30 s in all.

| Phase | From (UTC) | Seconds | Right | Not right | Mean ms | p95 ms | Max ms | Answered by |
|---|---|---|---|---|---|---|---|---|
| baseline | 19:44:44.129 | 210.0 | 4186 | 6 stale | 2.0 | 3.8 | 31.6 | frontend-1 2100, frontend-2 2092 |

## Interruptions

| From (UTC) | Seconds | Requests | What | Phase |
|---|---|---|---|---|
| 19:45:30.376 | 0.05 | 1 | 1 stale | baseline |
| 19:45:30.476 | 0.05 | 1 | 1 stale | baseline |
| 19:45:30.576 | 0.05 | 1 | 1 stale | baseline |
| 19:45:30.676 | 0.05 | 1 | 1 stale | baseline |
| 19:45:30.776 | 0.05 | 1 | 1 stale | baseline |
| 19:45:30.876 | 0.05 | 1 | 1 stale | baseline |

## Routing

| Time (UTC) | Instance | Change |
|---|---|---|
| 19:44:44.171 | search-frontend-1 | gateway: in |
| 19:44:44.171 | search-frontend-2 | gateway: in |
| 19:44:44.171 | search-frontend-1 | Consul: absent → passing |
| 19:44:44.171 | search-frontend-2 | Consul: absent → passing |
