import csv,glob,collections,statistics as st
d=collections.defaultdict(lambda: collections.defaultdict(list))
for f in sorted(glob.glob("*search-load*/results.csv")):
    cfg=f.split("_")[2].split("-")[-1]
    for r in csv.DictReader(open(f)):
        d[(cfg,int(r["client_concurrency"]))][r["metric"]].append(float(r["value"]))
print("| Config | Clientes | req/s (media r1-r3) | min-max | p50 ms | p95 ms | p99 ms | errores | stale |")
print("|---|---|---|---|---|---|---|---|---|")
for k in sorted(d):
    m=d[k]; err=sum(sum(m[x]) for x in ("http_error","connection_error","timeout","wrong","not_sent"))
    t=m["throughput"]
    print(f"| {k[0]} | {k[1]} | {st.mean(t):,.0f} | {min(t):,.0f}-{max(t):,.0f} | {st.mean(m['latency_p50']):.2f} | {st.mean(m['latency_p95']):.2f} | {st.mean(m['latency_p99']):.2f} | {err:.0f} | {sum(m['stale']):.0f} |")
