// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.sql.OutputCol;
import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A VALUE'S NOT-NULL TEST READS ITS OWN INPUTS (the #TS lean SQL's burndown, step C1, 2026-12-13): a WHERE or QUALIFY
 * conjunct (a QUALIFY's since step C2, where the line's check made the answer's filter one) {@code v IS NOT NULL} (or {@code NOT v IS NULL}) whose v a select below computes is replaced by v's own not-null
 * condition, written over the plain columns v is computed from, each passed up by name to the select that tests it.
 * <ul>
 *   <li>Exact on every database. A CASE is NULL exactly where the arm it takes is, so {@code CASE WHEN c THEN a ELSE b
 *       END IS NOT NULL} is {@code CASE WHEN c THEN a IS NOT NULL ELSE b IS NOT NULL END}, a NULL arm FALSE; an
 *       arithmetic of numbers, and a number cast to a Float, is NULL exactly where an operand is; so is a quotient whose
 *       divisor is never zero: a GREATEST with a positive literal over columns the dividend reads (a literal's sign
 *       choosing the SQL, the folds ruling as amended 2026-12-12), {@code NULLIF(x, 0)}, or an expression an earlier
 *       condition of its CASE tested {@code = 0}
 *       (that condition was not TRUE, so neither was the test). The conditions keep their order, so a check raises on
 *       the rows it raised on; only what raises nothing is taken apart.</li>
 *   <li>Why: Snowflake writes a computed column read from a level above out in full where it is read, so the #TS
 *       answer's filter ({@code WHERE value IS NOT NULL}) compiled each value, with every window and check under it, a
 *       second time. Read from the value's inputs as plain columns it reads none of that: reversion B 4.84 s to 2.89 s,
 *       regression B 3.24 s to 1.87 s, the correlation family 10% to 21% faster (docs/records/ts-lean-finish-2026-12-13/BURNDOWN.md). A boolean
 *       column computed beside the value and read from above saved nothing: it is the reading of a computed column
 *       that costs.</li>
 *   <li>The value is taken apart at the level that computes it, its inputs there read as they are; levels that only
 *       pass it on (by name, or through a star) are followed. A column exposed from deeper is one more definition the
 *       database writes out: reversion B followed into its quotient's windows saved nothing (5.0 s), stopped at the
 *       quotient's column it is 2.9 s.</li>
 *   <li>Where it does not reach, the filter is left as it is: a condition that would copy anything but plain columns
 *       and the value's own conditions (copied, a computation costs what it saved: the core set's Cypher statements,
 *       whose arms reduce a list); one that takes nothing apart (a column read again under its CASE saves nothing, and
 *       its passed columns can keep a level that would have been merged away: the island's Sharpe, 4.3 s to 4.8 s); a
 *       select that groups or removes duplicates; a testing select with a star (it would answer the columns brought
 *       up); a side of a join that pads it with NULLs; a source this pass does not follow (a common table expression,
 *       a union); a value computed by a window or an aggregate in its own select; a condition holding a subquery.</li>
 * </ul>
 */
final class NotNullColumns {

    private NotNullColumns() {
    }

    /** The prefix of a column passed up for a not-null test ({@code nn<k>_<column>}). */
    static final String PREFIX = "nn";

    /** Operators NULL exactly where an operand is (an arithmetic of numbers; a raise is no NULL). */
    private static final Set<SqlFn> STRICT = Collections.unmodifiableSet(EnumSet.of(SqlFn.PLUS, SqlFn.MINUS,
            SqlFn.TIMES, SqlFn.NEGATE, SqlFn.ABS));

    /** The table name a condition over a select's own outputs is written with, until its reader names the select. */
    private static final String SELF = "\u0000self";

    /** An expression map: {@link #expr} on each node, bottom up. */
    private abstract static class ExprMap extends SqlRewriter {
        SqlExpr apply(SqlExpr e) {
            return rewriteExpr(e);
        }
    }

    /** {@code q} with each not-null test of a computed value read from the value's own inputs. */
    static SqlQuery lean(SqlQuery q) {
        return new SqlRewriter() {
            @Override
            protected SqlQuery select(SqlSelect s) {
                return rewriteWhere(s);
            }
        }.rewrite(q);
    }

    /** {@code s} with each conjunct of its WHERE that tests a computed value not null read from the value's inputs. */
    private static SqlSelect rewriteWhere(SqlSelect s) {
        // a star in the testing select would pass the columns brought up into its own answer (#285's audit, 3)
        if (s.where() == null && s.qualify() == null || s.projections().isEmpty()
                || s.projections().stream().anyMatch(p -> p.expr() instanceof SqlExpr.Star
                        || p.expr() instanceof SqlExpr.StarExcept)) {
            return s;
        }
        // the WHERE's tests, then the QUALIFY's: a QUALIFY reads the select's rows as its WHERE does, after its windows,
        // and a test of a value a select below computes reads the same columns there (the plan's C2, 2026-12-13: a
        // line's check once a line is a QUALIFY of its count, and the answer's not-null filter after it joins it)
        SqlSource[] from = {s.from()};
        SqlExpr where = s.where() == null ? null : rewriteClause(s.where(), from);
        SqlExpr qualify = s.qualify() == null ? null : rewriteClause(s.qualify(), from);
        if (where == s.where() && qualify == s.qualify()) {
            return s;
        }
        return s.withFrom(from[0]).withWhere(where).withQualify(qualify);
    }

    /** {@code clause} with each conjunct that tests a computed value not null read from the value's inputs, the columns
     *  it brings up added to {@code from[0]}; {@code clause} itself where none is. */
    private static SqlExpr rewriteClause(SqlExpr clause, SqlSource[] from) {
        List<SqlExpr> conjuncts = new ArrayList<>();
        flatten(clause, conjuncts);
        boolean changed = false;
        for (int i = 0; i < conjuncts.size(); i++) {
            SqlExpr tested = testedNotNull(conjuncts.get(i));
            if (tested == null) {
                continue;
            }
            Holder h = new Holder(from[0], new Took());
            SqlExpr cond = at(tested, h, NONE_KNOWN);
            if (cond != null && h.changed && h.took.any) {
                conjuncts.set(i, tighten(cond));
                from[0] = h.from;
                changed = true;
            }
        }
        if (!changed) {
            return clause;
        }
        SqlExpr out = conjuncts.get(0);
        for (int i = 1; i < conjuncts.size(); i++) {
            out = SqlExpr.Call.of(SqlFn.AND, out, conjuncts.get(i));
        }
        return out;
    }

    /** The x of a conjunct {@code x IS NOT NULL} or {@code NOT x IS NULL}; null for any other conjunct. */
    private static @com.legend.base.Nullable SqlExpr testedNotNull(SqlExpr c) {
        if (!(ungroup(c) instanceof SqlExpr.Call call) || call.args().size() != 1) {
            return null;
        }
        if (call.fn() == SqlFn.IS_NOT_NULL) {
            return call.args().get(0);
        }
        if (call.fn() == SqlFn.NOT && ungroup(call.args().get(0)) instanceof SqlExpr.Call inner
                && inner.fn() == SqlFn.IS_NULL && inner.args().size() == 1) {
            return inner.args().get(0);
        }
        return null;
    }

    /** Whether a rewrite took any computation apart (an arithmetic, a quotient, a cast, a NULLIF, a GREATEST): one
     *  that only reads a column under its CASE again saves nothing, and its passed columns can keep a level that would
     *  have been merged away (the island's Sharpe, 4.3 s to 4.8 s, 2026-12-13). */
    private static final class Took {
        boolean any;
    }

    /** The FROM a test's rewrite reads and changes, and whether it changed. */
    private static final class Holder {
        SqlSource from;
        boolean changed;
        final Took took;

        Holder(SqlSource from, Took took) {
            this.from = from;
            this.took = took;
        }
    }

    /** No expression is yet known never to be zero. */
    private static final Set<SqlExpr> NONE_KNOWN = Set.of();

    /**
     * {@code e IS NOT NULL} at a select whose FROM is {@code h.from}, read from below where it can be: a column a source
     * computes, read as that value's condition over its inputs ({@link #liftFrom}); a CASE, its arms each tested (a NULL
     * arm FALSE); an expression NULL exactly where one of its operands is ({@link #strictOperands}), each operand
     * tested. Null where nothing is read from below, or where the condition would copy anything but plain columns and
     * the value's own conditions ({@link #plain}).
     */
    private static @com.legend.base.Nullable SqlExpr at(SqlExpr e, Holder h, Set<SqlExpr> nonZero) {
        boolean before = h.took.any;
        SqlExpr out = atOnce(e, h, nonZero);
        if (out == null) {
            h.took.any = before;
        }
        return out;
    }

    private static @com.legend.base.Nullable SqlExpr atOnce(SqlExpr e, Holder h, Set<SqlExpr> nonZero) {
        SqlExpr bare = ungroup(e);
        if (bare instanceof SqlExpr.Column col && col.table() != null) {
            // followed only where the value's own level takes something apart: else the column is read as it is
            Took below = new Took();
            Lifted l = liftFrom(h.from, col.table(), col.name(), below);
            if (l == null || !below.any) {
                return null;
            }
            h.from = l.source();
            h.changed = true;
            h.took.any = true;
            return l.condition();
        }
        List<SqlExpr> operands = strictOperands(bare, nonZero);
        if (operands != null) {
            h.took.any = true;
            boolean any = false;
            List<SqlExpr> terms = new ArrayList<>(operands.size());
            for (SqlExpr a : operands) {
                SqlExpr t = at(a, h, nonZero);
                any |= t != null;
                SqlExpr term = t != null ? t : plain(a, nonZero, h.took);
                if (term == null) {
                    return null;
                }
                terms.add(term);
            }
            return any ? and(terms) : null;
        }
        if (bare instanceof SqlExpr.Case c) {
            boolean any = false;
            Set<SqlExpr> known = new java.util.LinkedHashSet<>(nonZero);
            List<SqlExpr.Case.When> whens = new ArrayList<>(c.whens().size());
            for (SqlExpr.Case.When w : c.whens()) {
                SqlExpr arm = ungroup(w.then()) instanceof SqlExpr.NullLit ? null : at(w.then(), h, known);
                any |= arm != null;
                SqlExpr then = arm != null ? arm : plain(w.then(), known, h.took);
                if (then == null) {
                    return null;
                }
                whens.add(new SqlExpr.Case.When(w.condition(), then));
                known.addAll(zeroTested(w.condition()));
            }
            SqlExpr otherwise = c.otherwise() == null || ungroup(c.otherwise()) instanceof SqlExpr.NullLit ? null
                    : at(c.otherwise(), h, known);
            any |= otherwise != null;
            SqlExpr els = otherwise != null ? otherwise
                    : c.otherwise() == null ? new SqlExpr.BoolLit(false) : plain(c.otherwise(), known, h.took);
            if (els == null) {
                return null;
            }
            return any ? new SqlExpr.Case(whens, els, c.reason()) : null;
        }
        return null;
    }

    /**
     * {@code e IS NOT NULL}, exact, where it reads only plain columns and the value's own conditions: a NULL literal
     * FALSE, another literal TRUE, a column {@code c IS NOT NULL}, a CASE its arms each tested in their order (a missing
     * ELSE FALSE), an expression NULL exactly where one of its operands is ({@link #strictOperands}) its operands each
     * tested, {@code NULLIF(c, 0)} of a column tested as it is. Null for anything else: the test
     * would copy a computation from the value, and copied it costs what it saved (the core set's Cypher statements,
     * whose arms are a list's reduction, 2026-12-13).
     */
    private static @com.legend.base.Nullable SqlExpr plain(SqlExpr e, Set<SqlExpr> nonZero, Took took) {
        boolean before = took.any;
        SqlExpr out = plainOnce(e, nonZero, took);
        if (out == null) {
            took.any = before;
        }
        return out;
    }

    private static @com.legend.base.Nullable SqlExpr plainOnce(SqlExpr e, Set<SqlExpr> nonZero, Took took) {
        SqlExpr bare = ungroup(e);
        switch (bare) {
            case SqlExpr.NullLit n -> {
                return new SqlExpr.BoolLit(false);
            }
            case SqlExpr.IntLit i -> {
                return new SqlExpr.BoolLit(true);
            }
            case SqlExpr.FloatLit f -> {
                return new SqlExpr.BoolLit(true);
            }
            case SqlExpr.DecimalLit d -> {
                return new SqlExpr.BoolLit(true);
            }
            case SqlExpr.BoolLit b -> {
                return new SqlExpr.BoolLit(true);
            }
            case SqlExpr.StringLit s -> {
                return new SqlExpr.BoolLit(true);
            }
            case SqlExpr.Column c -> {
                return SqlExpr.Call.of(SqlFn.IS_NOT_NULL, c);
            }
            case SqlExpr.Case c -> {
                Set<SqlExpr> known = new java.util.LinkedHashSet<>(nonZero);
                List<SqlExpr.Case.When> whens = new ArrayList<>(c.whens().size());
                for (SqlExpr.Case.When w : c.whens()) {
                    SqlExpr then = plain(w.then(), known, took);
                    if (then == null) {
                        return null;
                    }
                    whens.add(new SqlExpr.Case.When(w.condition(), then));
                    known.addAll(zeroTested(w.condition()));
                }
                SqlExpr els = c.otherwise() == null ? new SqlExpr.BoolLit(false) : plain(c.otherwise(), known, took);
                return els == null ? null : new SqlExpr.Case(whens, els, c.reason());
            }
            default -> {
                List<SqlExpr> operands = strictOperands(bare, nonZero);
                if (operands != null) {
                    took.any = true;
                    List<SqlExpr> terms = new ArrayList<>(operands.size());
                    for (SqlExpr a : operands) {
                        SqlExpr t = plain(a, nonZero, took);
                        if (t == null) {
                            return null;
                        }
                        terms.add(t);
                    }
                    return and(terms);
                }
                SqlExpr x = nullIfZero(bare);
                if (x != null && ungroup(x) instanceof SqlExpr.Column) {
                    // NULL where the column is NULL or zero: tested as it is, over the plain column
                    return SqlExpr.Call.of(SqlFn.IS_NOT_NULL, bare);
                }
                return null;
            }
        }
    }

    /**
     * The operands of {@code e} (bare) that are all not NULL exactly where {@code e} is not NULL, where {@code e} raises
     * nothing: an arithmetic ({@link #STRICT}); a quotient whose divisor is never zero ({@link #nonZero}), for a
     * quotient of two numbers not NULL is not NULL wherever its divisor is not zero; a cast of a number to a Float.
     * Null for any other expression.
     */
    private static @com.legend.base.Nullable List<SqlExpr> strictOperands(SqlExpr bare, Set<SqlExpr> known) {
        if (bare instanceof SqlExpr.Call call && SqlExpr.raisesNothing(call)) {
            if (STRICT.contains(call.fn())) {
                return call.args();
            }
            if (call.fn() == SqlFn.DIVIDE && call.args().size() == 2 && nonZero(call.args().get(1), known)) {
                SqlExpr greatest = greatestUnder(call.args().get(1));
                if (greatest == null) {
                    return call.args();
                }
                // a divisor GREATEST(k > 0, e...): NULL where an e is NULL on some databases, never on others (#285's
                // audit, S2). Taken apart only where each e reads columns the dividend is NULL wherever they are (the
                // correlation's clamp c / greatest(1.0, abs(c))): then the quotient is NULL exactly where the dividend
                // is, on every database
                Set<SqlExpr> dividend = new java.util.HashSet<>();
                if (!strictColumns(call.args().get(0), dividend)) {
                    return null;
                }
                for (SqlExpr a : ((SqlExpr.Call) greatest).args()) {
                    Set<SqlExpr> read = new java.util.HashSet<>();
                    if (!literal(ungroup(a)) && (!strictColumns(a, read) || !dividend.containsAll(read))) {
                        return null;
                    }
                }
                return List.of(call.args().get(0));
            }
            return null;
        }
        if (bare instanceof SqlExpr.Cast c && c.target() == SqlType.Scalar.DOUBLE && SqlExpr.raisesNothing(c)
                && c.value().type() instanceof TypeFact.Typed t && numeric(t.type())) {
            return List.of(c.value());
        }
        return null;
    }

    /** The GREATEST under {@code e}'s casts to a Float; null where there is none. */
    private static @com.legend.base.Nullable SqlExpr greatestUnder(SqlExpr e) {
        SqlExpr bare = ungroup(e);
        if (bare instanceof SqlExpr.Cast c && c.target() == SqlType.Scalar.DOUBLE) {
            return greatestUnder(c.value());
        }
        return bare instanceof SqlExpr.Call call && call.fn() == SqlFn.GREATEST ? call : null;
    }

    /** Whether {@code e} is NULL wherever one of the columns it reads is (columns, arithmetics, number casts to a Float,
     *  over them): those columns into {@code into}. */
    private static boolean strictColumns(SqlExpr e, Set<SqlExpr> into) {
        SqlExpr bare = ungroup(e);
        if (bare instanceof SqlExpr.Column c) {
            into.add(c);
            return true;
        }
        if (literal(bare)) {
            return true;
        }
        List<SqlExpr> operands = bare instanceof SqlExpr.Call call && STRICT.contains(call.fn())
                && SqlExpr.raisesNothing(call) ? call.args()
                : bare instanceof SqlExpr.Cast c && c.target() == SqlType.Scalar.DOUBLE && SqlExpr.raisesNothing(c)
                        ? List.of(c.value()) : null;
        if (operands == null) {
            return false;
        }
        for (SqlExpr o : operands) {
            if (!strictColumns(o, into)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@code e} is never zero (it may be NULL): a number above zero ({@link #positive}); an expression an earlier
     * condition of an enclosing CASE tested {@code = 0} ({@code known}: that condition was not TRUE, so neither was the
     * test); a cast of such a number to a Float; a CASE each of whose arms is NULL or such.
     */
    private static boolean nonZero(SqlExpr e, Set<SqlExpr> known) {
        SqlExpr bare = ungroup(e);
        if (positive(bare) || known.contains(bare)) {
            return true;
        }
        if (bare instanceof SqlExpr.Cast c) {
            return c.target() == SqlType.Scalar.DOUBLE && SqlExpr.raisesNothing(c)
                    && c.value().type() instanceof TypeFact.Typed t && numeric(t.type()) && nonZero(c.value(), known);
        }
        if (nullIfZero(bare) != null) {
            return true;
        }
        if (bare instanceof SqlExpr.Case c) {
            Set<SqlExpr> armKnown = new java.util.LinkedHashSet<>(known);
            for (SqlExpr.Case.When w : c.whens()) {
                if (!(ungroup(w.then()) instanceof SqlExpr.NullLit) && !nonZero(w.then(), armKnown)) {
                    return false;
                }
                armKnown.addAll(zeroTested(w.condition()));
            }
            return c.otherwise() == null || ungroup(c.otherwise()) instanceof SqlExpr.NullLit
                    || nonZero(c.otherwise(), armKnown);
        }
        return false;
    }

    /** The expressions {@code condition} tests {@code = 0} as one of its disjuncts: where the condition is not TRUE,
     *  none of them is zero. Only expressions that raise nothing. */
    private static List<SqlExpr> zeroTested(SqlExpr condition) {
        List<SqlExpr> disjuncts = new ArrayList<>();
        disjuncts(condition, disjuncts);
        List<SqlExpr> out = new ArrayList<>();
        for (SqlExpr d : disjuncts) {
            if (ungroup(d) instanceof SqlExpr.Call eq && EqSame.isEquality(eq)) {
                SqlExpr a = ungroup(eq.args().get(0));
                SqlExpr b = ungroup(eq.args().get(1));
                if (zero(b) && SqlExpr.raisesNothing(a)) {
                    out.add(a);
                } else if (zero(a) && SqlExpr.raisesNothing(b)) {
                    out.add(b);
                }
            }
        }
        return out;
    }

    /** SQL's order comparisons: NULL where an operand is, else TRUE or FALSE. */
    private static final Set<SqlFn> ORDER = Collections.unmodifiableSet(EnumSet.of(SqlFn.LESS, SqlFn.LESS_EQUAL,
            SqlFn.GREATER, SqlFn.GREATER_EQUAL));

    /**
     * {@code e} (a test in a WHERE, where NULL is FALSE) with each {@code CASE WHEN c THEN FALSE ELSE x END} under its
     * ANDs and CASE arms written {@code NOT c AND x}, less x's NULL tests of the columns c compares, where that is
     * exact: c an OR of comparisons of columns and literals and NULL tests of columns, each column a comparison reads
     * tested not NULL in x, typed never NULL, or NULL-tested in c itself. Then c is NULL only where x is FALSE (so the
     * AND is FALSE or NULL where the CASE was FALSE), and c FALSE means every column it reads is not NULL (so x's tests
     * of them are TRUE). A NULL test the comparisons already make is not written again: Snowflake compiled reversion
     * B's filter in 4.9 s with {@code se IS NOT NULL} beside {@code se = 0}, 2.9 s without it (2026-12-13).
     */
    private static SqlExpr tighten(SqlExpr e) {
        SqlExpr bare = ungroup(e);
        if (bare instanceof SqlExpr.Call and && and.fn() == SqlFn.AND) {
            return and(and.args().stream().map(NotNullColumns::tighten).toList());
        }
        if (!(bare instanceof SqlExpr.Case c)) {
            return e;
        }
        List<SqlExpr.Case.When> whens = new ArrayList<>(c.whens().size());
        for (SqlExpr.Case.When w : c.whens()) {
            whens.add(new SqlExpr.Case.When(w.condition(), tighten(w.then())));
        }
        SqlExpr els = c.otherwise() == null ? null : tighten(c.otherwise());
        // only where x raises nothing: an AND keeps no order, and a check in x must stay in its branch (#285's audit, S1)
        if (whens.size() == 1 && els != null && ungroup(whens.get(0).then()) instanceof SqlExpr.BoolLit b
                && !b.value() && SqlExpr.raisesNothing(els)) {
            SqlExpr cond = whens.get(0).condition();
            Set<SqlExpr> compared = new java.util.LinkedHashSet<>();
            Set<SqlExpr> nullTested = new java.util.LinkedHashSet<>();
            if (comparesColumns(cond, compared, nullTested)) {
                List<SqlExpr> terms = new ArrayList<>();
                flatten(els, terms);
                Set<SqlExpr> testedNotNull = new java.util.HashSet<>();
                for (SqlExpr t : terms) {
                    if (ungroup(t) instanceof SqlExpr.Call nn && nn.fn() == SqlFn.IS_NOT_NULL) {
                        testedNotNull.add(ungroup(nn.args().get(0)));
                    }
                }
                boolean covered = compared.stream().allMatch(col -> testedNotNull.contains(col)
                        || nullTested.contains(col) || col.type() instanceof TypeFact.Typed t && !t.nullable());
                if (covered) {
                    List<SqlExpr> kept = new ArrayList<>();
                    kept.add(SqlExpr.Call.of(SqlFn.NOT, cond));
                    for (SqlExpr t : terms) {
                        if (!(ungroup(t) instanceof SqlExpr.Call nn && nn.fn() == SqlFn.IS_NOT_NULL
                                && (compared.contains(ungroup(nn.args().get(0)))
                                        || nullTested.contains(ungroup(nn.args().get(0)))))) {
                            kept.add(t);
                        }
                    }
                    return and(kept);
                }
            }
        }
        return new SqlExpr.Case(whens, els, c.reason());
    }

    /** Whether {@code c} is an OR of comparisons of columns and literals ({@link #ORDER}, an equality) and NULL tests of
     *  columns: the compared columns into {@code compared}, the NULL-tested ones into {@code nullTested}. */
    private static boolean comparesColumns(SqlExpr c, Set<SqlExpr> compared, Set<SqlExpr> nullTested) {
        List<SqlExpr> ds = new ArrayList<>();
        disjuncts(c, ds);
        for (SqlExpr d : ds) {
            if (!(ungroup(d) instanceof SqlExpr.Call call)) {
                return false;
            }
            if (call.fn() == SqlFn.IS_NULL && call.args().size() == 1
                    && ungroup(call.args().get(0)) instanceof SqlExpr.Column col) {
                nullTested.add(col);
                continue;
            }
            if (!(ORDER.contains(call.fn()) || EqSame.isEquality(call)) || call.args().size() != 2) {
                return false;
            }
            for (SqlExpr a : call.args()) {
                SqlExpr x = ungroup(a);
                if (x instanceof SqlExpr.Column col) {
                    compared.add(col);
                } else if (!literal(x)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** A number or text literal, or a cast of one. */
    private static boolean literal(SqlExpr e) {
        return switch (e) {
            case SqlExpr.IntLit i -> true;
            case SqlExpr.FloatLit f -> true;
            case SqlExpr.DecimalLit d -> true;
            case SqlExpr.StringLit s -> true;
            case SqlExpr.Cast c -> literal(ungroup(c.value()));
            default -> false;
        };
    }

    /** The x of {@code NULLIF(x, 0)} (NULL where x is NULL or zero, so never zero), where it raises nothing; null for
     *  any other expression. */
    private static @com.legend.base.Nullable SqlExpr nullIfZero(SqlExpr bare) {
        return bare instanceof SqlExpr.Call c && c.fn() == SqlFn.NULLIF && c.args().size() == 2
                && zero(ungroup(c.args().get(1))) && SqlExpr.raisesNothing(c) ? c.args().get(0) : null;
    }

    private static boolean zero(SqlExpr e) {
        return switch (e) {
            case SqlExpr.IntLit i -> i.value() == 0;
            case SqlExpr.FloatLit f -> f.value() == 0;
            case SqlExpr.DecimalLit d -> d.value().signum() == 0;
            case SqlExpr.Cast c -> c.target() instanceof SqlType.Decimal || c.target() == SqlType.Scalar.DOUBLE
                    || c.target() == SqlType.Scalar.INTEGER || c.target() == SqlType.Scalar.BIGINT
                    ? zero(ungroup(c.value())) : false;
            default -> false;
        };
    }

    private static void disjuncts(SqlExpr e, List<SqlExpr> out) {
        if (e instanceof SqlExpr.Group g) {
            disjuncts(g.inner(), out);
        } else if (e instanceof SqlExpr.Call c && c.fn() == SqlFn.OR) {
            c.args().forEach(a -> disjuncts(a, out));
        } else {
            out.add(e);
        }
    }

    /** Whether {@code e} is a number above zero wherever it is not NULL: a positive literal, a cast of one to a Float,
     *  a GREATEST with such an operand (where it is not NULL it is at least that operand, whether the database's
     *  GREATEST skips NULLs or not). A fact fixed by the program's own
     *  literals, never by row data (the folds ruling, amended 2026-12-12: a literal's sign may choose the SQL). */
    private static boolean positive(SqlExpr e) {
        SqlExpr bare = ungroup(e);
        return switch (bare) {
            case SqlExpr.IntLit i -> i.value() > 0;
            case SqlExpr.FloatLit f -> f.value() > 0;
            case SqlExpr.DecimalLit d -> d.value().signum() > 0;
            case SqlExpr.Cast c -> c.target() == SqlType.Scalar.DOUBLE && SqlExpr.raisesNothing(c) && positive(c.value());
            case SqlExpr.Call c -> c.fn() == SqlFn.GREATEST && SqlExpr.raisesNothing(c)
                    && c.args().stream().anyMatch(NotNullColumns::positive);
            default -> false;
        };
    }

    private static boolean numeric(SqlType t) {
        return t instanceof SqlType.Decimal || t == SqlType.Scalar.INTEGER || t == SqlType.Scalar.BIGINT
                || t == SqlType.Scalar.HUGEINT || t == SqlType.Scalar.DOUBLE;
    }

    /** The AND of {@code terms}, each once, a TRUE left out (TRUE where none is left). */
    private static SqlExpr and(List<SqlExpr> terms) {
        List<SqlExpr> flat = new ArrayList<>();
        for (SqlExpr t : terms) {
            flatten(t, flat);
        }
        List<SqlExpr> kept = new ArrayList<>();
        for (SqlExpr t : flat) {
            if (!(t instanceof SqlExpr.BoolLit b && b.value()) && !kept.contains(t)) {
                kept.add(t);
            }
        }
        if (kept.isEmpty()) {
            return new SqlExpr.BoolLit(true);
        }
        SqlExpr out = kept.get(0);
        for (int i = 1; i < kept.size(); i++) {
            out = SqlExpr.Call.of(SqlFn.AND, out, kept.get(i));
        }
        return out;
    }

    /** A source given the columns a value's not-null condition reads, and that condition over them. */
    private record Lifted(SqlSource source, SqlExpr condition) {
    }

    /** {@code from} with the source named {@code alias} passing up the inputs of {@code column}'s not-null condition,
     *  and that condition over {@code alias}; null where it cannot be. */
    private static @com.legend.base.Nullable Lifted liftFrom(SqlSource from, String alias, String column, Took took) {
        return switch (from) {
            case SqlSource.Subselect sub when alias.equals(sub.alias()) -> {
                LiftedQuery l = lift(sub.inner(), column, took);
                yield l == null ? null : new Lifted(new SqlSource.Subselect(l.query(), sub.alias(), sub.frameName()),
                        named(l.condition(), alias));
            }
            case SqlSource.Join j -> {
                // only a side the join never pads with NULLs: on a padded row every column brought up is NULL, and a
                // condition TRUE there would keep a row whose value is NULL (#285's audit, 2)
                Lifted left = j.kind().padsLeft() ? null : liftFrom(j.left(), alias, column, took);
                if (left != null) {
                    yield new Lifted(new SqlSource.Join(left.source(), j.right(), j.kind(), j.on()), left.condition());
                }
                Lifted right = j.kind().padsRight() ? null : liftFrom(j.right(), alias, column, took);
                yield right == null ? null
                        : new Lifted(new SqlSource.Join(j.left(), right.source(), j.kind(), j.on()), right.condition());
            }
            default -> null;
        };
    }

    /** A query passing up a value's not-null inputs, and the condition over its outputs (table {@link #SELF}). */
    private record LiftedQuery(SqlQuery query, SqlExpr condition) {
    }

    /**
     * {@code q} (a select) passing up the inputs of {@code column}'s not-null condition, and that condition over its
     * outputs: where the column is a CASE or an arithmetic the select computes, its condition over the select's sources'
     * columns ({@link #at}), each of those columns then projected by name; where it passes another source's column on,
     * that source's condition, its columns projected on. Null where it cannot be.
     */
    private static @com.legend.base.Nullable LiftedQuery lift(SqlQuery q, String column, Took took) {
        boolean before = took.any;
        LiftedQuery out = liftOnce(q, column, took);
        if (out == null) {
            took.any = before;
        }
        return out;
    }

    private static @com.legend.base.Nullable LiftedQuery liftOnce(SqlQuery q, String column, Took took) {
        if (!(q instanceof SqlSelect s) || s.distinct() || !s.groupBy().isEmpty() || s.having() != null
                || s.projections().isEmpty()) {
            return null;
        }
        SqlSelect.Projection p = null;
        for (SqlSelect.Projection candidate : s.projections()) {
            if (column.equals(candidate.outputName())) {
                if (p != null) {
                    return null;
                }
                p = candidate;
            }
        }
        SqlExpr value;
        if (p != null) {
            value = ungroup(p.expr());
        } else {
            // a column a star passes on is its source's column, read as it is
            String source = starSource(s, column);
            if (source == null) {
                return null;
            }
            value = SqlExpr.Column.derived(source, column);
        }
        Holder h = new Holder(s.from(), took);
        SqlExpr cond;
        if (value instanceof SqlExpr.Column passed && passed.table() != null) {
            Lifted below = liftFrom(s.from(), passed.table(), passed.name(), took);
            if (below == null) {
                return null;
            }
            h.from = below.source();
            cond = below.condition();
        } else if ((value instanceof SqlExpr.Case || strictOperands(value, NONE_KNOWN) != null)
                && !Fold.containsWindow(value)
                && !SqlAgg.aggregatesSelect(value)) {
            // taken apart at its own level only: its inputs there are read as they are, never followed further down,
            // for a column exposed from deeper is one more definition the database writes out (reversion B: 5.0 s
            // followed into its quotient's windows, 2.9 s stopped at the quotient's column, 2026-12-13)
            cond = plain(value, NONE_KNOWN, took);
            if (cond == null) {
                return null;
            }
        } else {
            return null;
        }
        // a subquery's own columns are not the select's sources': renamed with them it would read nothing (#285's
        // audit, 4)
        if (Fold.containsWindow(cond) || SqlAgg.aggregatesSelect(cond) || SqlProbes.containsSubquery(cond)) {
            return null;
        }
        // each column of the select's sources the condition reads, passed on by name: through a star that passes it
        // under its own name, else projected (one projection a column, under a name no output of the select has)
        SqlSelect widened = s.withFrom(h.from);
        Set<String> taken = new java.util.HashSet<>();
        widened.outputs().forEach(o -> taken.add(o.name()));
        Map<SqlExpr.Column, String> passed = new LinkedHashMap<>();
        List<SqlSelect.Projection> ps = new ArrayList<>(s.projections());
        SqlExpr up = new ExprMap() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                if (!(e instanceof SqlExpr.Column c) || c.table() == null || SELF.equals(c.table())) {
                    return e;
                }
                String name = passed.computeIfAbsent(c, k -> {
                    for (SqlSelect.Projection existing : ps) {
                        if (existing.expr().equals(k) && existing.outputName() != null) {
                            return existing.outputName();
                        }
                    }
                    if (java.util.Objects.equals(k.table(), starSource(widened, k.name()))) {
                        return k.name();
                    }
                    String fresh = fresh(taken, k.name());
                    taken.add(fresh);
                    // declared like any projection, so a star above passes it on and its readers find its type
                    ps.add(new SqlSelect.Projection(k, fresh, k.type() instanceof TypeFact.Typed t
                            ? new OutputCol(fresh, t.type(), t.nullable(), OutputCol.Origin.DERIVED) : null));
                    return fresh;
                });
                return retable(c, SELF, name, OutputCol.Origin.DERIVED);
            }
        }.apply(cond);
        return new LiftedQuery(widened.withProjections(ps), up);
    }

    /**
     * The alias of the one source whose column {@code column} a star of {@code s} passes on under its own name, where no
     * named projection of {@code s} has that name; null where none does, or more than one could.
     */
    private static @com.legend.base.Nullable String starSource(SqlSelect s, String column) {
        String found = null;
        for (SqlSelect.Projection p : s.projections()) {
            if (column.equals(p.outputName())) {
                return null;
            }
            String table;
            if (p.expr() instanceof SqlExpr.Star star) {
                table = star.table();
            } else if (p.expr() instanceof SqlExpr.StarExcept se && !se.except().contains(column)) {
                table = se.table();
            } else {
                continue;
            }
            List<String> owners = new ArrayList<>();
            owners(s.from(), table, column, owners);
            for (String o : owners) {
                if (found != null && !found.equals(o)) {
                    return null;
                }
                found = o;
            }
        }
        return found;
    }

    /** The aliases of the plain sources under {@code from} (named {@code table} where it is not null) that output
     *  {@code column}. */
    private static void owners(SqlSource from, @com.legend.base.Nullable String table, String column,
            List<String> out) {
        if (from instanceof SqlSource.Join j) {
            owners(j.left(), table, column, out);
            owners(j.right(), table, column, out);
            return;
        }
        String alias = from.alias();
        if (alias != null && (table == null || table.equals(alias))
                && from.outputs().stream().anyMatch(o -> column.equals(o.name()))) {
            out.add(alias);
        }
    }

    /** A name not in {@code taken}. */
    private static String fresh(Set<String> taken, String base) {
        for (int k = 0; ; k++) {
            String name = PREFIX + k + "_" + base;
            if (!taken.contains(name)) {
                return name;
            }
        }
    }

    /** {@code cond} (over a select's outputs, table {@link #SELF}) with its columns read from {@code alias}. */
    private static SqlExpr named(SqlExpr cond, String alias) {
        return new ExprMap() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                return e instanceof SqlExpr.Column c && SELF.equals(c.table())
                        ? retable(c, alias, c.name(), c.origin()) : e;
            }
        }.apply(cond);
    }

    /** {@code c}'s value read as {@code table.name}, its type and nullability kept, through the stamped door. */
    private static SqlExpr.Column retable(SqlExpr.Column c, String table, String name,
            OutputCol.@com.legend.base.Nullable Origin origin) {
        return c.type() instanceof TypeFact.Typed t ? SqlExpr.Column.of(table, name, t.type(), t.nullable(),
                origin != null ? origin : OutputCol.Origin.DERIVED) : SqlExpr.Column.derived(table, name);
    }

    private static SqlExpr ungroup(SqlExpr e) {
        SqlExpr x = e;
        while (x instanceof SqlExpr.Group g) {
            x = g.inner();
        }
        return x;
    }

    private static void flatten(SqlExpr e, List<SqlExpr> out) {
        if (e instanceof SqlExpr.Group g) {
            flatten(g.inner(), out);
        } else if (e instanceof SqlExpr.Call c && c.fn() == SqlFn.AND) {
            c.args().forEach(a -> flatten(a, out));
        } else {
            out.add(e);
        }
    }
}
