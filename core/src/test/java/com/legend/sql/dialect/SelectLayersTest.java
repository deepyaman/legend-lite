// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A chain of windowed levels laid out again, each value once at its lowest level ({@link SelectLayers}, 2026-11-04,
 * #169): two words' identical windows computed once, a ranking function's arguments read as any value's, a column of
 * the bottom's source carried up, a value that may raise kept, and a chain of row values alone left to the lowering.
 * Each answer is DuckDB's own, against the query written by hand.
 */
class SelectLayersTest {

    private static final SqlSource.Table PRICES = new SqlSource.Table("PRICES", "t0", List.of(), false,
            java.util.Map.of(), com.legend.sql.NameQuoting.BARE);

    private static SqlExpr.Column col(String table, String name) {
        return "t0".equals(table) ? SqlExpr.Column.physical(table, name) : SqlExpr.Column.derived(table, name);
    }

    private static SqlSelect.Projection as(SqlExpr e, String name) {
        return new SqlSelect.Projection(e, name, null);
    }

    /** {@code fn(arg) OVER (PARTITION BY SYMBOL ORDER BY DAY)} over {@code table}. */
    private static SqlExpr over(String table, SqlAgg fn) {
        return new SqlExpr.WindowCall(fn, List.of(col(table, "SYMBOL")),
                List.of(new SqlSelect.SortKey(col(table, "DAY"), true, null, null)), null);
    }

    private static SqlAgg avg(SqlExpr x) {
        return new SqlAgg.Reducer(SqlAgg.Fn.AVG, List.of(x), false, List.of());
    }

    private static SqlSelect level(SqlSource from, SqlSelect.Projection... ps) {
        return SqlSelect.starOf(from).withProjections(List.of(ps));
    }

    private static SqlSource below(SqlSelect s, String alias) {
        return new SqlSource.Subselect(s, alias, null);
    }

    /** The levels of {@code q}, top down. */
    private static List<SqlSelect> levels(SqlQuery q) {
        List<SqlSelect> out = new ArrayList<>();
        for (SqlSelect s = assertInstanceOf(SqlSelect.class, q); ; s = (SqlSelect) ((SqlSource.Subselect) s.from())
                .inner()) {
            out.add(s);
            if (!(s.from() instanceof SqlSource.Subselect)) {
                return out;
            }
        }
    }

    /** Three levels: a running mean of CLOSE, its double, and the same running mean again beside the double. */
    private static SqlSelect twoWords() {
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(col("t0", "CLOSE"), "CLOSE"), as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(col("t1", "CLOSE"), "CLOSE"), as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"),
                        new SqlExpr.IntLit(2)), "b"));
        return level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(col("t2", "b"), "b"), as(over("t2", avg(col("t2", "CLOSE"))), "c"));
    }

    @Test
    void twoWordsIdenticalWindowsAreOneWindowAtTheLowestLevel() throws SQLException {
        SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(twoWords());
        List<SqlSelect> levels = levels(out);
        assertEquals(2, levels.size(), "the mean at the first level, the double and the mean read at the second");
        assertEquals(List.of("SYMBOL", "DAY", "b", "c"),
                levels.get(0).projections().stream().map(SqlSelect.Projection::outputName).toList(),
                "the top's columns, in its order, under its names");
        String sql = new DuckDb().render(out);
        assertEquals(1, sql.split("AVG\\(", -1).length - 1, "one window: " + sql);
        assertEquals(answer("SELECT SYMBOL, DAY, AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) * 2 AS b,"
                + " AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) AS c FROM PRICES"), answer(sql));
    }

    @Test
    void aRankingFunctionsArgumentsAreItsReads() throws SQLException {
        // LAG's arguments are no child of its window's (a ranking function is no expression): read as any value's,
        // the lag one level above the mean its argument doubles
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"), new SqlExpr.IntLit(2)), "b"));
        SqlSelect l3 = level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(over("t2", new SqlAgg.RankingFn(SqlAgg.Fn.LAG, List.of(col("t2", "b"), new SqlExpr.IntLit(1)))),
                        "l"));
        SqlSelect l4 = level(below(l3, "t3"), as(col("t3", "SYMBOL"), "SYMBOL"), as(col("t3", "DAY"), "DAY"),
                as(SqlExpr.Call.of(SqlFn.PLUS, col("t3", "l"), new SqlExpr.IntLit(1)), "m"));
        assertEquals(3, levels(new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(l4)).size(),
                "the mean; the lag of its double; the lag's sum, a level above the lag");
        assertEquals(answer("SELECT SYMBOL, DAY, LAG(m * 2, 1) OVER (PARTITION BY SYMBOL ORDER BY DAY) + 1 AS m FROM"
                + " (SELECT SYMBOL, DAY, AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) AS m FROM PRICES)"),
                answer(new DuckDb().render(l4)));
    }

    @Test
    void aColumnOfTheSourceIsCarriedUpToItsReaders() throws SQLException {
        // the bottom's CLOSE less its running mean, written as one expression over the source: the mean a value of its
        // own at the first level, the difference at the second -- CLOSE a column of the first level read there, never
        // the source's name out of its scope
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(SqlExpr.Call.of(SqlFn.MINUS, col("t0", "CLOSE"), over("t0", avg(col("t0", "CLOSE")))), "z"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(over("t1", avg(col("t1", "z"))), "zz"));
        SqlSelect l3 = level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(SqlExpr.Call.of(SqlFn.PLUS, col("t2", "zz"), new SqlExpr.IntLit(1)), "r"));
        SqlSelect l4 = level(below(l3, "t3"), as(col("t3", "SYMBOL"), "SYMBOL"), as(col("t3", "DAY"), "DAY"),
                as(col("t3", "r"), "r"));
        SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(l4);
        assertEquals(3, levels(out).size(), "the mean; the difference and its mean; the sum");
        String sql = new DuckDb().render(out);
        assertEquals(answer("SELECT SYMBOL, DAY, AVG(z) OVER (PARTITION BY SYMBOL ORDER BY DAY) + 1 AS r FROM"
                + " (SELECT SYMBOL, DAY, CLOSE - AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) AS z FROM PRICES)"),
                answer(sql), sql);
    }

    @Test
    void aChainOfRowValuesAloneIsTheLowerings() {
        // no window: the lowering's fold and SelectMerge lay it out (its budget for a value read twice is theirs)
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"),
                as(SqlExpr.Call.of(SqlFn.PLUS, col("t0", "CLOSE"), col("t0", "CLOSE")), "x"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"),
                as(SqlExpr.Call.of(SqlFn.PLUS, col("t1", "x"), col("t1", "x")), "y"));
        assertSame(l2, new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(l2));
    }

    @Test
    void aLevelThatFiltersGroupsOrCutsEndsTheChain() {
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect cut = new SqlSelect(l1.projections(), false, PRICES, null, List.of(), null, null, List.of(), 5L,
                null, List.of());
        SqlSelect over = level(below(cut, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"),
                as(over("t1", avg(col("t1", "a"))), "aa"));
        assertSame(over, new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(over), "a LIMIT's rows are its level's own");
        SqlSelect filtered = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"),
                as(over("t1", avg(col("t1", "a"))), "aa")).withWhere(SqlExpr.Call.of(SqlFn.GREATER, col("t1", "a"),
                        new SqlExpr.IntLit(1)));
        assertSame(filtered, new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(filtered), "a filter over a window's value is a level");
    }

    @Test
    void aRandomDrawIsAValueOfItsOwnLevel() {
        // the A2' review's finding 1 (2026-11-06): RANDOM() read twice above a window is one draw read twice -- never
        // written into each reader, which would draw twice (the lowering's Fold.nondeterministic, the Cypher island's
        // WITH rand() AS r RETURN r = r): its level ends the chain
        for (SqlFn draw : List.of(SqlFn.RANDOM, SqlFn.GUID)) {
            SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                    as(SqlExpr.Call.of(draw), "r"), as(col("t0", "CLOSE"), "CLOSE"));
            SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "r"), "a"), as(col("t1", "r"), "b"),
                    as(over("t1", avg(col("t1", "CLOSE"))), "s"));
            assertSame(l2, new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(l2), draw + ": its draw a column of its own level");
        }
    }

    /** {@code CASE WHEN t.n > 100 THEN <raise> ELSE otherwise END}: the #TS library's check once a line, which never
     *  fires over {@link #answer}'s rows. */
    private static SqlExpr check(String table, SqlExpr otherwise) {
        return new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.GREATER, col(table, "n"),
                new SqlExpr.IntLit(100)), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                        com.legend.sql.RaiseKind.DIVIDE_BY_ZERO, List.of())))), otherwise, SqlExpr.Reason.RAISE);
    }

    /** Three levels: a running count and mean of CLOSE; the mean's double, under a WHERE {@code where}; the mean again. */
    private static SqlSelect checkedWords(SqlExpr where) {
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(col("t0", "CLOSE"), "CLOSE"), as(over("t0", new SqlAgg.Reducer(SqlAgg.Fn.COUNT,
                        List.of(col("t0", "CLOSE")), false, List.of())), "n"), as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(col("t1", "CLOSE"), "CLOSE"), as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"),
                        new SqlExpr.IntLit(2)), "b")).withWhere(where);
        return level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(col("t2", "b"), "b"), as(over("t2", avg(col("t2", "CLOSE"))), "c"));
    }

    @Test
    void aWhereThatOnlyChecksIsReadThroughAndWrittenAgainAsAWhere() throws SQLException {
        // the plan's step C2 (2026-12-13): a WHERE each of whose conjuncts is TRUE or a raise keeps every row, so the
        // chain reads through it -- the two means are one window -- and the check is written again as a WHERE of the
        // level its reads allow, never a column (an unread column an engine may skip), once
        SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity())
                .rewriteRoot(checkedWords(check("t1", new SqlExpr.BoolLit(true))));
        List<SqlSelect> levels = levels(out);
        assertEquals(2, levels.size(), "the count and the mean at the first level, the check over them at the second");
        assertTrue(levels.get(0).where() != null && levels.get(1).where() == null, "the check a WHERE of the second");
        for (SqlSelect level : levels) {
            for (SqlSelect.Projection p : level.projections()) {
                assertTrue(!(p.expr() instanceof SqlExpr.Case), "no column is the check: " + p.outputName());
            }
        }
        String sql = new DuckDb().render(out);
        assertEquals(1, sql.split("AVG\\(", -1).length - 1, "one window: " + sql);
        assertEquals(1, sql.split("> 100", -1).length - 1, "the check once: " + sql);
        assertEquals(answer("SELECT SYMBOL, DAY, AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) * 2 AS b,"
                + " AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) AS c FROM PRICES"), answer(sql));
    }

    @Test
    void aQualifyThatOnlyChecksAtTheTopIsWrittenWhereItsReadsAre() throws SQLException {
        // the outermost word's check (the plan's step C2, 2026-12-13): a QUALIFY of the statement's top whose window
        // counts each date's rows -- written again as a WHERE over that count, computed at the level of the columns it
        // partitions by, never a window over the whole statement; its ORDER BY kept, by the column it sorts by
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(col("t0", "CLOSE"), "CLOSE"), as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(col("t1", "CLOSE"), "CLOSE"), as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"), new SqlExpr.IntLit(2)), "b"));
        SqlExpr count = new SqlExpr.WindowCall(new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(col("t2", "CLOSE")), false,
                List.of()), List.of(col("t2", "SYMBOL"), col("t2", "DAY")), List.of(), null);
        SqlExpr checked = new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.GREATER, count,
                new SqlExpr.IntLit(100)), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                        com.legend.sql.RaiseKind.DIVIDE_BY_ZERO, List.of())))), new SqlExpr.BoolLit(true),
                SqlExpr.Reason.RAISE);
        SqlSelect top = level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(col("t2", "b"), "b")).withQualify(checked)
                .withOrderBy(List.of(SqlSelect.SortKey.asc(col("t2", "DAY"))));
        SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(top);
        List<SqlSelect> levels = levels(out);
        assertTrue(levels.stream().allMatch(l -> l.qualify() == null), "no QUALIFY");
        assertTrue(levels.stream().anyMatch(l -> l.where() != null), "the check a WHERE");
        assertEquals(1, levels.get(0).orderBy().size(), "the ORDER BY kept");
        String sql = new DuckDb().render(out);
        assertEquals(1, sql.split("> 100", -1).length - 1, "the check once: " + sql);
        assertTrue(sql.indexOf("COUNT(") > sql.indexOf("FROM (") && sql.indexOf("COUNT(") < sql.indexOf("> 100"),
                "the count a column of the level below the check: " + sql);
        assertEquals(answer("SELECT SYMBOL, DAY, AVG(CLOSE) OVER (PARTITION BY SYMBOL ORDER BY DAY) * 2 AS b FROM PRICES"
                + " ORDER BY DAY"), answer(sql));
    }

    @Test
    void aTopQualifysFilterStaysAboveEveryWindowItsCheckGoesWhereItsReadsAre() throws SQLException {
        // the answer's own filter beside the check in the top's QUALIFY (total_return B's, excess D's): the check is
        // written where its reads are, the filter stays the top's, a WHERE above every window -- it drops rows the
        // windows below read
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(col("t0", "CLOSE"), "CLOSE"), as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(col("t1", "CLOSE"), "CLOSE"), as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"), new SqlExpr.IntLit(2)), "b"));
        SqlExpr count = new SqlExpr.WindowCall(new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(col("t2", "CLOSE")), false,
                List.of()), List.of(col("t2", "SYMBOL"), col("t2", "DAY")), List.of(), null);
        SqlExpr checked = new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.GREATER, count,
                new SqlExpr.IntLit(100)), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                        com.legend.sql.RaiseKind.DIVIDE_BY_ZERO, List.of())))), new SqlExpr.BoolLit(true),
                SqlExpr.Reason.RAISE);
        SqlExpr kept = SqlExpr.Call.of(SqlFn.GREATER, col("t2", "b"), new SqlExpr.IntLit(30));
        SqlSelect top = level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                as(col("t2", "b"), "b")).withQualify(SqlExpr.Call.of(SqlFn.AND, checked, kept))
                .withOrderBy(List.of(SqlSelect.SortKey.asc(col("t2", "DAY"))));
        SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(top);
        List<SqlSelect> levels = levels(out);
        assertTrue(levels.stream().allMatch(l -> l.qualify() == null), "no QUALIFY");
        String sql = new DuckDb().render(out);
        assertEquals(1, sql.split("> 100", -1).length - 1, "the check once: " + sql);
        assertTrue(sql.lastIndexOf("> 30") > sql.lastIndexOf("AVG("), "the filter above the window: " + sql);
        assertEquals(answer("SELECT SYMBOL, DAY, b FROM (SELECT SYMBOL, DAY, AVG(CLOSE) OVER (PARTITION BY SYMBOL"
                + " ORDER BY DAY) * 2 AS b FROM PRICES) WHERE b > 30 ORDER BY DAY"), answer(sql), sql);
        // the ORDER BY kept: the rows come back by DAY
        List<String> days = column(sql, 2);
        List<String> sorted = new ArrayList<>(days);
        sorted.sort(null);
        assertEquals(sorted, days, sql);
    }

    /** Column {@code i} of {@code sql}'s rows over the small PRICES, in the order the database returns them. */
    private static List<String> column(String sql, int i) throws SQLException {
        List<String> out = new ArrayList<>();
        for (String row : answer(sql, false)) {
            out.add(row.split("\\|", -1)[i - 1]);
        }
        return out;
    }

    @Test
    void aTopFilterThatIsAColumnIsReadAsTheColumn() throws SQLException {
        // a Boolean column read as the answer's filter beside the check (#289's third audit): read as the column the
        // chain carries up, never its expression written again at the top -- the bottom's t0.FLAG is out of scope
        // there, and a window's call is no WHERE's
        SqlExpr flagAll = new SqlExpr.WindowCall(new SqlAgg.Reducer(SqlAgg.Fn.BOOL_AND, List.of(col("t0", "FLAG")),
                false, List.of()), List.of(col("t0", "SYMBOL")), List.of(), null);
        SqlSelect l1 = level(PRICES, as(col("t0", "SYMBOL"), "SYMBOL"), as(col("t0", "DAY"), "DAY"),
                as(col("t0", "CLOSE"), "CLOSE"), as(col("t0", "FLAG"), "FLAG"), as(flagAll, "w"),
                as(over("t0", avg(col("t0", "CLOSE"))), "a"));
        SqlSelect l2 = level(below(l1, "t1"), as(col("t1", "SYMBOL"), "SYMBOL"), as(col("t1", "DAY"), "DAY"),
                as(col("t1", "CLOSE"), "CLOSE"), as(col("t1", "FLAG"), "FLAG"), as(col("t1", "w"), "w"),
                as(SqlExpr.Call.of(SqlFn.TIMES, col("t1", "a"), new SqlExpr.IntLit(2)), "b"));
        SqlExpr count = new SqlExpr.WindowCall(new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(col("t2", "CLOSE")), false,
                List.of()), List.of(col("t2", "SYMBOL"), col("t2", "DAY")), List.of(), null);
        SqlExpr checked = new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.GREATER, count,
                new SqlExpr.IntLit(100)), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                        com.legend.sql.RaiseKind.DIVIDE_BY_ZERO, List.of())))), new SqlExpr.BoolLit(true),
                SqlExpr.Reason.RAISE);
        for (String flag : List.of("FLAG", "w")) {
            SqlSelect top = level(below(l2, "t2"), as(col("t2", "SYMBOL"), "SYMBOL"), as(col("t2", "DAY"), "DAY"),
                    as(col("t2", "b"), "b")).withQualify(SqlExpr.Call.of(SqlFn.AND, checked, col("t2", flag)));
            SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity()).rewriteRoot(top);
            assertTrue(levels(out).stream().allMatch(l -> l.qualify() == null), "no QUALIFY");
            String sql = new DuckDb().render(out);
            assertEquals(1, sql.split("> 100", -1).length - 1, "the check once: " + sql);
            assertEquals(flag.equals("w") ? 1 : 0, sql.split("BOOL_AND\\(", -1).length - 1, "the window: " + sql);
            String filter = flag.equals("FLAG") ? "FLAG" : "BOOL_AND(FLAG) OVER (PARTITION BY SYMBOL)";
            assertEquals(answer("SELECT SYMBOL, DAY, b FROM (SELECT SYMBOL, DAY, " + filter + " AS f, AVG(CLOSE)"
                    + " OVER (PARTITION BY SYMBOL ORDER BY DAY) * 2 AS b FROM PRICES) WHERE f"), answer(sql),
                    flag + ": " + sql);
        }
    }

    @Test
    void aWhereThatCanDropARowEndsTheChain() {
        // a check whose ELSE is FALSE or NULL drops a row: a filter, whose rows are its level's own -- the chain stops
        // there, so the mean above it reads the rows it kept, a window of its own, never the one below
        for (SqlExpr otherwise : List.of(new SqlExpr.BoolLit(false), new SqlExpr.NullLit())) {
            SqlQuery out = new SelectLayers(java.util.function.UnaryOperator.identity())
                    .rewriteRoot(checkedWords(check("t1", otherwise)));
            String sql = new DuckDb().render(out);
            assertEquals(2, sql.split("AVG\\(", -1).length - 1, "ELSE " + otherwise + ", two windows: " + sql);
            assertTrue(sql.indexOf("> 100") > sql.lastIndexOf("AVG("), "the filter under the mean above it: " + sql);
        }
    }

    /** {@code sql}'s rows over a small PRICES, sorted, each a line. */
    private static List<String> answer(String sql) throws SQLException {
        return answer(sql, true);
    }

    /** {@code sql}'s rows over a small PRICES, each a line, sorted where {@code sort}. */
    private static List<String> answer(String sql, boolean sort) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:duckdb:"); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE PRICES (SYMBOL VARCHAR, DAY DATE, CLOSE DOUBLE, FLAG BOOLEAN)");
            s.execute("INSERT INTO PRICES VALUES ('A', DATE '2024-01-01', 10, TRUE), ('A', DATE '2024-01-02', 11,"
                    + " FALSE), ('A', DATE '2024-01-03', 13, TRUE), ('A', DATE '2024-01-04', 12, TRUE),"
                    + " ('B', DATE '2024-01-01', 50, TRUE), ('B', DATE '2024-01-02', 48, TRUE),"
                    + " ('B', DATE '2024-01-03', 51, TRUE)");
            List<String> rows = new ArrayList<>();
            try (ResultSet r = s.executeQuery(sql)) {
                int n = r.getMetaData().getColumnCount();
                while (r.next()) {
                    StringBuilder b = new StringBuilder();
                    for (int i = 1; i <= n; i++) {
                        Object o = r.getObject(i);
                        b.append(i > 1 ? "|" : "").append(o instanceof Number x ? String.format(java.util.Locale.ROOT,
                                "%.9f", x.doubleValue()) : String.valueOf(o));
                    }
                    rows.add(b.toString());
                }
            }
            if (sort) {
                rows.sort(null);
            }
            assertTrue(!rows.isEmpty(), sql);
            return rows;
        }
    }
}
