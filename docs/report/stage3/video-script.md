# Script of the video (DP-12)

> This was the plan. The [video](https://www.youtube.com/watch?v=hPsuonWpJaU) shows design A only, because the
> laboratory session was interrupted: its scenes and minutes are in section 5.8 of the report.

**5 to 6 minutes; never more than 10.** Recorded in the lab, on the assigned machines. The three of
us appear. YouTube, unlisted, with exactly this title:
`[Stage 3] Search Engine Project – BigData-Ulpgc (ULPGC)`.

Rehearse it once. Every scene shows, on screen, the run ID it belongs to (statement 7.1).

| Time | Who | On screen | What to say |
|---|---|---|---|
| 0:00–0:30 | Daniel P. | The four machines, then the diagram of the README | Who we are; a search engine that keeps working if a machine dies; two designs |
| 0:30–1:15 | Daniel R. | The diagram of A and that of B | A: each search machine has the whole index. B: they share it. What each one gains |
| 1:15–2:00 | Carlos | `hostname` and `docker ps` on each machine; the node × task matrix | Two of each service on different machines; any worker does any task, and this is the evidence |
| 2:00–2:50 | Daniel P. | `gateway.sh status`, Consul's page, four searches: `X-Served-By` changes | How a worker is found, and that only those that are ready answer |
| 2:50–4:20 | Daniel P., Carlos | `run_watch.py` on one half; on the other, **kill a worker**, later start it | Before: what we expect. After: it left the pool in N seconds, failed requests, who took its tasks, and it came back with the same index digest |
| 4:20–5:00 | Carlos | The reconciler: nothing lost, nothing twice | Availability and integrity are different questions |
| 5:00–5:45 | Daniel R. | The table A against B | Which one we choose, why, and what would change our mind |

Before recording:

- [ ] Both designs deployed once and the fault already tried: no surprises on camera
- [ ] Big letters in the terminal, notifications off
- [ ] A scene recorded again is better than an explained mistake; do not cut inside the failure
- [ ] The link, in the README and on the cover of the report
