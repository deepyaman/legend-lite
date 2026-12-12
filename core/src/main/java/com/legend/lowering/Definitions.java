// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlWith;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * WHAT A STATEMENT'S SOURCES DEFINE THEIR COLUMNS AS, by alias: a column read {@code t.c} is the subselect's or the
 * common table expression's projection named {@code c}, followed through the columns passed on by name and through
 * stars. A name that two sources (or two common table expressions) share is not followed. Read by the lowering's
 * passes that leave out a check a column's definition below makes needless ({@link NonNegative}: a root of a
 * column non-negative by construction; {@link KeyedCounts}: a check of a count a key made 1).
 */
final class Definitions {

    private final Map<String, SqlSource> sources;
    private final Set<String> twice;
    private final Map<String, SqlQuery> ctes;

    private Definitions(Map<String, SqlSource> sources, Set<String> twice, Map<String, SqlQuery> ctes) {
        this.sources = sources;
        this.twice = twice;
        this.ctes = ctes;
    }

    /** The sources {@code q} reads, by alias, and its common table expressions, by name. */
    static Definitions of(SqlQuery q) {
        Map<String, SqlSource> sources = new HashMap<>();
        Set<String> twice = new HashSet<>();
        Map<String, SqlQuery> ctes = new HashMap<>();
        new com.legend.sql.SqlRewriter() {
            @Override
            protected SqlSource source(SqlSource s) {
                if (!(s instanceof SqlSource.Join) && !(s instanceof SqlSource.Dual)
                        && sources.put(s.alias(), s) != null) {
                    twice.add(s.alias());
                }
                return s;
            }

            @Override
            protected SqlQuery with(SqlWith w) {
                w.ctes().forEach(c -> {
                    if (ctes.put(c.name(), c.query()) != null) {
                        twice.add("cte " + c.name());
                    }
                });
                return w;
            }
        }.rewrite(q);
        return new Definitions(sources, twice, ctes);
    }

    /** Whether the statement reads no source a column could be defined by. */
    boolean isEmpty() {
        return sources.isEmpty();
    }

    /** What {@code col} reads, followed down; null where it is not found or is not followed. */
    @com.legend.base.Nullable SqlExpr of(SqlExpr.Column col) {
        if (col.table() == null || twice.contains(col.table())) {
            return null;
        }
        return definition(sources.get(col.table()), col.name(), 0);
    }

    /** The expression {@code src} defines its column {@code name} by, followed through columns passed on by name and
     *  stars; null where it is not a subselect's or a CTE's own select, or is not found. */
    private @com.legend.base.Nullable SqlExpr definition(@com.legend.base.Nullable SqlSource src, String name,
            int depth) {
        SqlQuery inner = switch (src) {
            case null -> null;
            case SqlSource.Subselect s -> s.inner();
            case SqlSource.Cte c -> twice.contains("cte " + c.name()) ? null : ctes.get(c.name());
            default -> null;
        };
        if (depth > 32 || !(inner instanceof SqlSelect sel)) {
            return null;
        }
        if (sel.projections().isEmpty()) {
            return sel.from() instanceof SqlSource.Join || sel.from() instanceof SqlSource.Dual
                    ? null : definition(sel.from(), name, depth + 1);
        }
        for (SqlSelect.Projection p : sel.projections()) {
            String out = p.alias() != null ? p.alias() : p.expr() instanceof SqlExpr.Column c ? c.name() : null;
            if (name.equals(out)) {
                if (p.expr() instanceof SqlExpr.Column c && c.table() != null && !twice.contains(c.table())) {
                    SqlExpr below = definition(sources.get(c.table()), c.name(), depth + 1);
                    return below != null ? below : p.expr();
                }
                return p.expr();
            }
        }
        return null;
    }
}
