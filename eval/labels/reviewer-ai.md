# How the two AI sheets were made (for sections 4.2.3, 4.3 and 4.6)

## reviewer-ai.csv, the reference

- 2026-12-26: labelled by a separate Claude agent (Claude Opus 5.6) from a copy of the reviewer kit, before anything was scored.
- SHA-256 of reviewer-ai.csv: a14687422babc0305a8f309271539fe2f6755807833944c3cdeb6a8844f22daa
- It read each measured plan; no script applied the limits. 24 of 44 statements have a note.
- Not fully blank: its start context held titles of the project notes, commit titles and earlier messages about the plan, without rules, results or labels.
- Unclear in the guide: bitmap rows found by the index or left after the filter (it took found by the index); steps with 0 rows; rows per worker or in total.
- Comments in db/schema.sql and db/seed.sql hint at what the tool looks for. Both reviewers can read them.

## reviewer-ai-2.csv

- 2026-12-26, after the first sheet had been scored: labelled the same way by a separate agent with another model,
  Claude Sonnet 5.6. It was decided beforehand that the first sheet stays the reference.
- SHA-256: 08197dc57747bd5536b6c828e7f1a779c003810947bf2817c26691323dd49e63
- 19 of 44 statements have a note. Its log shows that it opened files only in its copy of the kit.
- Its start context held titles of the project notes, commit titles and the user's messages, one of which says that RQ1
  had been scored with AI labels. It held no rules, results or labels.
- All 352 cells are the same as in the first sheet. The two models are related, so this is no independent confirmation.
