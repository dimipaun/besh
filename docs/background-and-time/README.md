# `&` and `time`: background jobs and timing at the prompt

**Status: implemented on 2026-12-28. `besh-client` 0.3.0 is on npm; the server part is in 0.4.0, which the owner releases ([`RELEASING.md`](../../RELEASING.md)).**

- Owner: Dimi Paun
- Date: 2026-12-28
- Checked against: `origin/main` at `e1b5f8f`
- Numbers taken, continuing [`../client-files`](../client-files/implementation-plan.md): decisions `D41`–`D42`, findings `F121`–`F134`, unverified `U15`, assumptions `A15`–`A17`, tasks `T59`–`T64`.

| File | Role |
| --- | --- |
| [`spec.md`](spec.md) | The spec as received. No typos were corrected. |
| [`reconciliation.md`](reconciliation.md) | The amended spec: assumptions, findings, the owner's decisions, UNVERIFIED. **Wins over `spec.md`.** |
| [`implementation-plan.md`](implementation-plan.md) | Slices and tasks, levels, critical path, the kept edges. |
| [`implementation-plan.graph.json`](implementation-plan.graph.json) | The plan's tasks as the graph `fugaro plan graph` reads. |
