# The #TS library's checks of a line's rows, written once and checked once a statement (2026-12-12)

**Signed off:** the user, 2026-12-12: "Yes audit, yes design, yes check add" (the first draft). Revised twice the same
day: after its audit (the check before FILTER; who decides is not the translator), then, on the user's question
"Shouldn't this be an optimization pass in the compiler pipeline?", to two lowering passes with no library change,
measured below. This revision signed off: the user, 2026-12-12: "Do the rest of the work measured so we don't go off
script" and "What's missing from design A signoff thought we went through that 3 times" (it had been parked by its
author, not by the user, when the remaining gain measured modest after #260 and #264). Built as two PRs, each
measured on Snowflake before and after, in the order of the lean SQL program's plan
(`docs/records/ts-lean-finish-2026-12-13/PLAN.md`).

## The problem

The review of the SQL's guards (2026-12-12, the user: "do a holistic review of all of these sql guards") measured
what each check costs in the #TS words' Snowflake SQL, taken at #260's b76ff107fa (since merged; the scripts are in
`docs/records/ts-guards-review-2026-12-12/`): the gallery's 215 statements (Gal), the documents' 29 (Doc) and the
island's 443 captured statements (Isl; the lean SQL design counts the island's statements as 442, taken a day before). The product's own guards are small: a divisor's zero check, a root's sign
check, a date's range (the review's items B, C and D, separate PRs). The largest by far are the library's own checks,
written as Pure's `fail`:

- **D8**, `timeseries::lines::once` (`projects/timeseries/model.pure`): a word that reads its line in order refuses a
  line with several rows on one date (register S149; the user, 2026-11-06). Called in 55 places in the library.
- **D1**, `timeseries::lines::single`: two lines meet where both have several rows on one date (the time model's D1,
  R6). Called 21 times, on 15 lines of the library.

Each word counts its line's rows on each date (`lines::perPeriod`: `COUNT(*) OVER (PARTITION BY line, date)`) and wraps
its value in `CASE WHEN CASE WHEN n > 1 THEN <raise> ELSE TRUE END THEN v ELSE NULL END`:

| | Gal | Doc | Isl |
|---|---|---|---|
| raises of a library check | 477 | 241 | 1,311 |
| of them distinct (statement, condition) | 234 | 65 | 561 |
| their bytes, and share of all SQL | 140 KB, 19.7% | 82 KB, 20.9% | 428 KB, 20.2% |
| two-key count windows `PARTITION BY a, b` | 267 | 69 | 816 |
| projections holding a library check | 249 | 93 | 661 |

Two costs follow. Half or more of the raises are repeats (243 of 477, 176 of 241, 750 of 1,311): the same check pasted
into each expression that reads the checked value. And a projection that holds a raise is one no pass may drop unread,
merge, or move (`SqlExpr.raisesNothing`): 371, 121 and 957 projections hold one (the product's own guards included).
On Snowflake, which compiles each column written out in full through every level below, both are compile time.

## The rulings it rests on

- The checks stay what they are: the same queries refused, with the same words (S149, D1). A refusal is an answer
  (`docs/decisions/upstream-fidelity-tenet.md`: never "a NULL where Pure raises"); nothing here answers where today it
  refuses, or refuses where today it answers.
- The #TS language's R8 (`docs/TIMESERIES_LANGUAGE_2026_10_29.md`): FILTER removes rows after everything is computed --
  a word reads rows FILTER drops, and its check sees them.
- The second tenet (`docs/TENETS.md`, the user, 2026-11-03: "Java parses and binds; Pure decides"): what is refused is
  Pure's to decide; the translator may not pick a meaning or refuse one by a derived fact, and a fact reaches the
  library as data or a type, never as a choice Java made for it (`TsTranslatorGuardrailTest`).
- The lean SQL design's "What it will not do": no branching of the lowering by database, no level staged in a temporary
  table.

## The approach

Two lowering passes, each its own PR, each with every answer and every refusal unchanged. No library change, no new
type, nothing in the translator: the checks stay the library's `fail`, and the passes are semantics-preserving
rewrites of the SQL, as the lowering's other passes are.

**A1. A checked value is written once, then read by name.** The lowering's fold (`Fold`) copies a small column into
each expression that reads it; a column that holds a raise is copied with its raise. Where a column holds a check, it
stays at its level and its readers read it by name, as a column a rule copies too often already does
(`Fold.overCopied`). The check is evaluated on the same rows (the column's), once. It is also what makes A2 safe: the
check that remains must be a value the answer reads, never a side effect an engine may skip (a measured prototype that
folded later checks to TRUE lost a refusal on DuckDB, which merged two levels and short-circuited the remaining check).

**A2. A passed key check establishes the key.** Once a select evaluates a check `CASE WHEN n > 1 THEN <raise> ELSE TRUE
END` over `n = COUNT(*) OVER (PARTITION BY k)` on every row, the rows above it are unique on k: the statement raised
otherwise. `KeyedCounts` already carries a declared key upward (through plain columns, a key narrowed by a `WHERE col = literal`, a join on the other
side's whole key, a GROUP BY, a CTE) and folds a count over a key to 1; A2 lets a passed check be such a key, so a
later word's count of the same line folds to 1, and its check reads the first check's value by name (A1) instead of
counting again. Placement is unchanged: each check is where its word puts it (after the source's WHERE, before FILTER,
R8); only a later copy over the same rows reuses the first.

**Measured (2026-12-12, main 98570429ad, Snowflake SQL; a prototype, never committed):**

| | gallery raises (215) | documents raises (29) | documents compile (EXPLAIN, best of 2) |
|---|---|---|---|
| at 98570429ad (the problem's table above was taken at b76ff107fa) | 483 | 246 | 32.5 s |
| checks of a count a key made 1 decided (#271, merged: its check can never raise) | 482 | 97 | 31.2 s |
| A2 | 376 | 81 | 29.6 s |
| one check per line per statement (the first draft's target: each line's check written once, its stamp) | 249 | 62 | 28.1 s |

Of the gallery's checks A2 leaves, 124 are copies of one check inside one select (a value's check repeated in its
WHERE, or in each window reading it): A1's target, which brings A2 to about that target's 249. What neither reaches: two
UNION ALL branches over one shared line (10 in all) and a chain of meetings (one).

Why not a check statement of its own in the plan, ahead of the answer: a second statement is a second round trip and a
second scan on every database, and its verdict would reach Java to raise, which the execution tenet keeps in the
database. The check inside the statement is the database's, as today.

## What it will not do

- Change which data is refused, or the refusal's words.
- Touch the product's own guards (division, root, date range: the review's items B to E, separate PRs).
- Change the library or the translator.

## The proof

- The answers and the refusals: `//core:ts_documents_test`, `ts_island_test`, `ts_adversarial_test`,
  `ts_gsquant_parity_test`, `timeseries_library_test`, the replay's targets and the corpus stay green; the refusal tests
  (D8, D1) keep their words, with a new one whose tie sits only in rows FILTER drops (refused today, and after);
  `TsTranslatorGuardrailTest` stays green; Snowflake by `run-cloud` on each PR's final commit.
- The sizes: the counts above re-measured with the scripts in `docs/records/ts-guards-review-2026-12-12/`, and the lean
  SQL pins move down only.
- The target: Snowflake's compile of the gallery, the documents and the island, before and after each step.

## Tier and landing

Tier 2 (`core/`). Two PRs, A1 then A2, each audited at an effort proportional to it, with `run-cloud` on
its final commit.
