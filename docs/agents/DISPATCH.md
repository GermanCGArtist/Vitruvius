# Delegation and resume protocol

Sol owns design, code, initial examples, technical review and acceptance. Use deterministic validation scripts before assigning repetitive reviews. Start with at most four concurrent workers and disjoint write paths. Reuse an existing worker for related batches when available. Start new workers with a self-contained [brief](templates/BRIEF.md) and no inherited chat history where supported.

| Work | Preferred model | Effort | Target startup tokens |
|---|---|---|---|
| Coordination and integration | gpt-6.2-sol | high | 5–10k |
| Formatting and metadata | gpt-6-luna | low | 1–2k |
| Writing and independent audit | gpt-6-luna | medium | 2–5k |
| Visual checks | gpt-6.1-terra | medium | 2–4k plus images |

These are targets. Use available equivalents when necessary and record substitutions. Give visual workers original images and expected states. Flag unavailable images as unverified. Writers use approved templates, exact UI labels, expected results and recovery steps. Auditors return evidence and gaps. Escalate ambiguous behaviour to Sol.

## Repeatable dispatch

1. Claim a queue row. Store one brief per batch at docs/agents/work/<ID>.md using the template. Supply its relevant contents directly to the worker. Include only task-specific decisions and applicable instructions.
2. Keep a generated index mapping feature IDs to source paths, controls, node definitions, configuration and evidence. Key each cached output by target version, input fingerprints, generator and schema version. Include indirect dependencies. Rebuild affected entries on change. If provenance is missing, verify before reuse. Keep generated caches outside published pages.
3. On resume compare the checkpoint with current inputs and outputs. Continue at the first incomplete or invalidated step. Preserve verified work. If the checkpoint is missing, reconstruct from the assigned outputs and tests before repeating work.
4. Save the checkpoint in the worker's own brief before pausing or handing off. Report only changed paths, verification evidence, blockers and next action. Never store credentials, personal data or chat transcripts.
5. Sol reviews changes, updates TASKS and HANDOFF and records actual usage when available, review time and rework. Compare a small delegated batch with comparable direct work before scaling. Stop delegating tasks where review erases the benefit.
