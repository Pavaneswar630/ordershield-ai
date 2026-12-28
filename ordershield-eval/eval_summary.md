# OrderShield API evaluation summary

The committed runner defines 60 labelled dispute cases. No live API baseline is recorded in this checkout because the application was not running against an isolated evaluation database during implementation. Run `python ordershield-eval/run_api_eval.py` against disposable staging to replace this table with measured values and save per-case output.

| Metric | Baseline |
| --- | --- |
| Action accuracy | Not measured |
| Tool-call accuracy | Not measured |
| Policy citation accuracy | Not measured |
| p50 / p95 latency | Not measured |
| Estimated input/output tokens | Not measured |
| Estimated API cost | Not measured; supply token pricing flags |

Token counts are explicitly estimates from request/response sizes, not provider-reported usage. The runner reports case-level actual tool-call names exposed by `ResolutionPlan.toolCalls`.
