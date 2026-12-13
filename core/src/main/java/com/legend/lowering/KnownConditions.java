// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * A CONDITION KNOWN WHERE IT IS READ (the lean SQL's finishing plan, step 2, 2026-12-13): two identities of SQL's
 * conditions, each exact on every database within the bounds below, so a value read again under its own condition is
 * written once.
 * <ol>
 *   <li>In a CASE arm's THEN, a {@code CASE WHEN c THEN x END} (no ELSE, or ELSE NULL) whose condition is that arm's
 *       own is {@code x}: the arm is taken only where its condition is TRUE, and the same expression of the same row
 *       is TRUE again. Only a condition of that row's own values, the same each time it is read ({@link #rowOnly}): no
 *       draw ({@code SqlFn.drawsAfresh}: two places of {@code random()} are two values; #278's audit, Q4), no window,
 *       aggregate or subquery. Only an expression of that row is read so -- never inside a window, an aggregate or a
 *       subquery, which read other rows.</li>
 *   <li>In the condition of a CASE arm that raises nothing, a conjunct {@code x IS NOT NULL} beside a comparison of
 *       {@code x} whose other side raises nothing is left out, the comparison standing where the earlier of the two
 *       stood: where {@code x} is NULL the comparison is NULL, and a WHEN that is NULL is not taken, as one that is
 *       FALSE is not. Only where every other conjunct raises nothing ({@link #othersQuiet}): the test's FALSE ended
 *       the AND, and a NULL in its place lets the database read the conjuncts after it (H2 reads an AND's right side
 *       where its left is NULL; #278's audit, Q1 and Q2: a division by zero after the test raised where Pure answers).
 *       {@code x} itself may raise: the comparison reads it where the test read it, never later. Never under an OR or
 *       a NOT, where NULL and FALSE differ. A WHERE's, a QUALIFY's and a HAVING's own conjuncts, and a check's (an arm
 *       that raises), are not this pass's: their null tests are kept, as Snowflake plans by them -- left out there,
 *       two_grids C compiled in 4.0 s against 2.0 s, guide-14 in 0.98 s against 0.40 s (measured 2026-12-13); a value
 *       CASE standing inside one is leaned as anywhere.</li>
 * </ol>
 * The pairs trade's position ({@code CASE WHEN z > 2 THEN -1 WHEN z < -2 THEN 1 ELSE 0 END} over a z-score, SQL's
 * NULL logic spelled in Pure as {@code z IS NOT NULL AND z > 2}, each z its points' {@code CASE WHEN <points> THEN
 * zscore END} under a CASE of the same points) read the z-score four times and its points five, each written out in
 * full on Snowflake: spec-13 compiled in 10.7 s; with position read lean, 7.9 s (measured by hand, 2026-12-13).
 */
final class KnownConditions {

    private KnownConditions() {
    }

    /** {@code q} with each value its own condition makes known read as it is ({@link KnownConditions}). */
    static SqlQuery lean(SqlQuery q) {
        return new SqlRewriter() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                return e instanceof SqlExpr.Case c ? arms(c) : e;
            }
        }.rewrite(q);
    }

    /** {@code c} with each arm's condition {@link #condition leaned} and its THEN read under it ({@link #under}). */
    private static SqlExpr arms(SqlExpr.Case c) {
        List<SqlExpr.Case.When> whens = new ArrayList<>(c.whens().size());
        boolean changed = false;
        for (SqlExpr.Case.When w : c.whens()) {
            SqlExpr cond = SqlExpr.raisesNothing(w.then()) ? condition(w.condition()) : w.condition();
            SqlExpr then = under(w.then(), w.condition());
            if (cond != w.condition() || then != w.then()) {
                changed = true;
            }
            whens.add(new SqlExpr.Case.When(cond, then));
        }
        return changed ? new SqlExpr.Case(whens, c.otherwise(), c.reason()) : c;
    }

    /** {@code e}, read where {@code known} is TRUE: each {@code CASE WHEN known THEN x END} in it, through its row's
     *  own operators, CASEs, casts and parentheses, is {@code x}. */
    private static SqlExpr under(SqlExpr e, SqlExpr known) {
        return switch (e) {
            case SqlExpr.Case c when c.whens().size() == 1 && (c.otherwise() == null
                    || c.otherwise() instanceof SqlExpr.NullLit) && c.whens().get(0).condition().equals(known)
                    && rowOnly(known) ->
                    under(c.whens().get(0).then(), known);
            case SqlExpr.Case c -> {
                List<SqlExpr.Case.When> whens = new ArrayList<>(c.whens().size());
                boolean changed = false;
                for (SqlExpr.Case.When w : c.whens()) {
                    SqlExpr cond = under(w.condition(), known);
                    SqlExpr then = under(w.then(), known);
                    changed |= cond != w.condition() || then != w.then();
                    whens.add(new SqlExpr.Case.When(cond, then));
                }
                SqlExpr otherwise = c.otherwise() == null ? null : under(c.otherwise(), known);
                changed |= otherwise != c.otherwise();
                yield changed ? new SqlExpr.Case(whens, otherwise, c.reason()) : c;
            }
            case SqlExpr.Call call -> {
                List<SqlExpr> args = new ArrayList<>(call.args().size());
                boolean changed = false;
                for (SqlExpr a : call.args()) {
                    SqlExpr b = under(a, known);
                    changed |= b != a;
                    args.add(b);
                }
                yield changed ? SqlExpr.Call.of(call.fn(), args.toArray(SqlExpr[]::new)) : call;
            }
            case SqlExpr.Cast cast -> {
                SqlExpr v = under(cast.value(), known);
                yield v == cast.value() ? cast : new SqlExpr.Cast(v, cast.target(), cast.reason());
            }
            case SqlExpr.Group g -> {
                SqlExpr v = under(g.inner(), known);
                yield v == g.inner() ? g : new SqlExpr.Group(v, g.type());
            }
            default -> e;   // a column, a literal; a window, an aggregate or a subquery reads other rows
        };
    }

    /** {@code cond}, a condition, with each conjunct {@code x IS NOT NULL} beside a comparison of {@code x}
     *  ({@link #comparesNull}) left out where the others raise nothing ({@link #othersQuiet}), the comparison standing
     *  where the earlier of the two stood. */
    static SqlExpr condition(SqlExpr cond) {
        List<SqlExpr> conjuncts = new ArrayList<>();
        flatten(cond, conjuncts);
        boolean changed = false;
        for (boolean again = conjuncts.size() > 1; again; ) {
            again = false;
            for (int i = 0; i < conjuncts.size() && !again; i++) {
                if (!(conjuncts.get(i) instanceof SqlExpr.Call test) || test.fn() != SqlFn.IS_NOT_NULL
                        || test.args().size() != 1) {
                    continue;
                }
                for (int j = 0; j < conjuncts.size(); j++) {
                    if (j != i && comparesNull(conjuncts.get(j), test.args().get(0)) && othersQuiet(conjuncts, i, j)) {
                        conjuncts.set(Math.min(i, j), conjuncts.get(j));
                        conjuncts.remove(Math.max(i, j));
                        changed = again = true;
                        break;
                    }
                }
            }
        }
        if (!changed) {
            return cond;
        }
        SqlExpr out = conjuncts.get(0);
        for (int i = 1; i < conjuncts.size(); i++) {
            out = SqlExpr.Call.of(SqlFn.AND, out, conjuncts.get(i));
        }
        return out;
    }

    /** Whether every conjunct but the {@code i}th and the {@code j}th raises nothing: then none can raise where the
     *  test, left out, would have ended the AND before it. */
    private static boolean othersQuiet(List<SqlExpr> conjuncts, int i, int j) {
        for (int k = 0; k < conjuncts.size(); k++) {
            if (k != i && k != j && !SqlExpr.raisesNothing(conjuncts.get(k))) {
                return false;
            }
        }
        return true;
    }

    /** Whether {@code e} reads only its row's own values, the same each time it is read: columns and literals under
     *  calls that draw nothing ({@code SqlFn.drawsAfresh}), CASEs, casts and parentheses -- no window, aggregate,
     *  subquery or list. */
    private static boolean rowOnly(SqlExpr e) {
        boolean leaf = e instanceof SqlExpr.Column || e instanceof SqlExpr.StringLit || e instanceof SqlExpr.IntLit
                || e instanceof SqlExpr.FloatLit || e instanceof SqlExpr.DecimalLit || e instanceof SqlExpr.BoolLit
                || e instanceof SqlExpr.NullLit || e instanceof SqlExpr.DateLit || e instanceof SqlExpr.TimestampLit
                || e instanceof SqlExpr.TimeLit;
        if (leaf) {
            return true;
        }
        boolean node = e instanceof SqlExpr.Call c && !c.fn().drawsAfresh() && !c.fn().producesList()
                || e instanceof SqlExpr.Case || e instanceof SqlExpr.Cast || e instanceof SqlExpr.Group;
        return node && e.children().stream().allMatch(KnownConditions::rowOnly);
    }

    /** {@code e}'s conjuncts, through its ANDs and parentheses. */
    private static void flatten(SqlExpr e, List<SqlExpr> out) {
        if (e instanceof SqlExpr.Group g) {
            flatten(g.inner(), out);
        } else if (e instanceof SqlExpr.Call c && c.fn() == SqlFn.AND) {
            c.args().forEach(a -> flatten(a, out));
        } else {
            out.add(e);
        }
    }

    /** SQL's order comparisons, NULL where either side is (an equality is the equality classes' to say: EqSame). */
    private static final Set<SqlFn> ORDER = Collections.unmodifiableSet(
            EnumSet.of(SqlFn.LESS, SqlFn.LESS_EQUAL, SqlFn.GREATER, SqlFn.GREATER_EQUAL));

    /** Whether {@code e} is a comparison one side of which is {@code x} (under parentheses and casts to a number,
     *  {@link #bare}) and the other raises nothing: NULL wherever {@code x} is. {@code x} itself may raise
     *  ({@link #condition} keeps the comparison where the test stood); the other side the test's AND might never have
     *  read. */
    private static boolean comparesNull(SqlExpr e, SqlExpr x) {
        SqlExpr inner = e instanceof SqlExpr.Group g ? g.inner() : e;
        if (!(inner instanceof SqlExpr.Call c) || c.args().size() != 2
                || !ORDER.contains(c.fn()) && !EqSame.isEquality(c)) {
            return false;
        }
        SqlExpr bx = bare(x);
        boolean left = bare(c.args().get(0)).equals(bx);
        boolean right = bare(c.args().get(1)).equals(bx);
        return left && SqlExpr.raisesNothing(c.args().get(1)) || right && SqlExpr.raisesNothing(c.args().get(0));
    }

    /** {@code e} under its parentheses and its casts to a number that raise nothing: NULL exactly where the value is.
     *  Never a cast to text or a time, which a dialect may write as a value of a NULL (SQLite: a Decimal's text is a
     *  printf, '0.00' for a NULL; a date's time the constant '00:00:00'; #278's audit, as #277's on NullGuards). */
    private static SqlExpr bare(SqlExpr e) {
        SqlExpr x = e;
        while (x instanceof SqlExpr.Group || x instanceof SqlExpr.Cast c && toNumber(c) && SqlExpr.raisesNothing(c)) {
            x = x instanceof SqlExpr.Group g ? g.inner() : ((SqlExpr.Cast) x).value();
        }
        return x;
    }

    private static boolean toNumber(SqlExpr.Cast c) {
        return c.target() instanceof SqlType.Decimal || c.target() == SqlType.Scalar.INTEGER
                || c.target() == SqlType.Scalar.BIGINT || c.target() == SqlType.Scalar.HUGEINT
                || c.target() == SqlType.Scalar.DOUBLE;
    }
}
