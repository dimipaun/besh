# Host control: what a large existing shell needs from besh

**Status: implemented on 2026-12-26 in pull requests #75 to #91, with the release prepared in T40. The 0.2.0 release itself is still to be made by the owner.**

- Owner: Dimi Paun
- Date: 2026-12-26
- Checked against: `origin/main` at `c093cb4`
- Numbers taken, continuing [`../server-side-shell`](../server-side-shell/README.md): decisions `D24`–`D32`, findings `F51`–`F86`, unverified `U7`–`U9`, open items `O6`–`O9`, assumptions `A7`–`A10`, tasks `T28`–`T41`, contracts `C2`–`C3`, integrations `I2`–`I3`.

| File | Role |
| --- | --- |
| [`spec.md`](spec.md) | The spec as received. No typos were corrected. |
| [`reconciliation.md`](reconciliation.md) | The amended spec: assumptions, findings, the owner's decisions, open items, UNVERIFIED. **Wins over `spec.md`.** |
| [`implementation-plan.md`](implementation-plan.md) | Slices and tasks, levels, critical path, the broken and kept edges. |
| [`implementation-plan.graph.json`](implementation-plan.graph.json) | The plan's tasks as the graph `fugaro plan graph` reads. |
