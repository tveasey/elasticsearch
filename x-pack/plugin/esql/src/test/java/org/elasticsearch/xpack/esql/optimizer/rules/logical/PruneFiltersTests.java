/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the Elastic License
 * 2.0; you may not use this file except in compliance with the Elastic License
 * 2.0.
 */

package org.elasticsearch.xpack.esql.optimizer.rules.logical;

import org.elasticsearch.test.ESTestCase;
import org.elasticsearch.xpack.esql.core.expression.Expression;
import org.elasticsearch.xpack.esql.core.expression.FieldAttribute;
import org.elasticsearch.xpack.esql.core.expression.Literal;
import org.elasticsearch.xpack.esql.core.type.DataType;
import org.elasticsearch.xpack.esql.expression.predicate.logical.And;
import org.elasticsearch.xpack.esql.expression.predicate.logical.Not;
import org.elasticsearch.xpack.esql.expression.predicate.logical.Or;
import org.elasticsearch.xpack.esql.expression.predicate.nulls.IsNull;
import org.elasticsearch.xpack.esql.plan.logical.Filter;
import org.elasticsearch.xpack.esql.plan.logical.LogicalPlan;
import org.elasticsearch.xpack.esql.plan.logical.local.LocalRelation;

import static org.elasticsearch.xpack.esql.EsqlTestUtils.ONE;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.TWO;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.as;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.getFieldAttribute;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.greaterThanOf;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.lessThanOf;
import static org.elasticsearch.xpack.esql.EsqlTestUtils.relation;
import static org.elasticsearch.xpack.esql.core.tree.Source.EMPTY;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.sameInstance;

public class PruneFiltersTests extends ESTestCase {
    private static final Literal NULL = new Literal(EMPTY, null, DataType.NULL);

    private static LogicalPlan prune(Expression condition) {
        return new PruneFilters().apply(new Filter(EMPTY, relation(), condition));
    }

    private static Expression prunedCondition(Expression condition) {
        return as(prune(condition), Filter.class).condition();
    }

    // WHERE a > 1 AND null => no rows
    public void testNullInConjunctionPrunesTheFilter() {
        FieldAttribute a = getFieldAttribute("a");
        as(prune(new And(EMPTY, greaterThanOf(a, ONE), NULL)), LocalRelation.class);
        as(prune(new And(EMPTY, NULL, greaterThanOf(a, ONE))), LocalRelation.class);
    }

    // WHERE a > 1 OR null => WHERE a > 1
    public void testNullInDisjunctionIsDropped() {
        FieldAttribute a = getFieldAttribute("a");
        Expression gt = greaterThanOf(a, ONE);
        assertThat(prunedCondition(new Or(EMPTY, gt, NULL)), equalTo(gt));
        assertThat(prunedCondition(new Or(EMPTY, NULL, gt)), equalTo(gt));
        as(prune(new Or(EMPTY, NULL, NULL)), LocalRelation.class);
    }

    // WHERE a > 1 AND (a < 2 OR null) => WHERE a > 1 AND a < 2
    public void testNullIsFoldedThroughNestedAndOr() {
        FieldAttribute a = getFieldAttribute("a");
        Expression gt = greaterThanOf(a, ONE);
        Expression lt = lessThanOf(a, TWO);
        assertThat(prunedCondition(new And(EMPTY, gt, new Or(EMPTY, lt, NULL))), equalTo(new And(EMPTY, gt, lt)));
        // WHERE a > 1 OR (a < 2 AND null) => WHERE a > 1
        assertThat(prunedCondition(new Or(EMPTY, gt, new And(EMPTY, lt, NULL))), equalTo(gt));
    }

    /**
     * {@code NOT (a IS NULL AND null)} is true for every row with an {@code a}, so the conjunction must not become
     * {@code null}, which would make the filter drop every row.
     */
    public void testNullInConjunctionUnderNotIsKept() {
        FieldAttribute a = getFieldAttribute("a");
        Expression condition = new Not(EMPTY, new And(EMPTY, new IsNull(EMPTY, a), NULL));
        Filter filter = new Filter(EMPTY, relation(), condition);
        assertThat(new PruneFilters().apply(filter), sameInstance(filter));
    }

    /**
     * {@code NOT (a > 1 OR null)} is null, not true, for a row where {@code a > 1} is false, so the disjunction must not
     * become {@code a > 1}, which would make the filter keep that row.
     */
    public void testNullInDisjunctionUnderNotIsKept() {
        FieldAttribute a = getFieldAttribute("a");
        Expression condition = new Not(EMPTY, new Or(EMPTY, greaterThanOf(a, ONE), NULL));
        Filter filter = new Filter(EMPTY, relation(), condition);
        assertThat(new PruneFilters().apply(filter), sameInstance(filter));
    }

    // WHERE a < 2 OR NOT (a > 1 AND null): the part under NOT is left alone
    public void testOnlyTheTopLevelIsFolded() {
        FieldAttribute a = getFieldAttribute("a");
        Expression underNot = new Not(EMPTY, new And(EMPTY, greaterThanOf(a, ONE), NULL));
        Expression condition = new Or(EMPTY, new Or(EMPTY, lessThanOf(a, TWO), NULL), underNot);
        assertThat(prunedCondition(condition), equalTo(new Or(EMPTY, lessThanOf(a, TWO), underNot)));
    }
}
