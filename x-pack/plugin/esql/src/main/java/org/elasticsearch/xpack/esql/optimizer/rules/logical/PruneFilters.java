/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the Elastic License
 * 2.0; you may not use this file except in compliance with the Elastic License
 * 2.0.
 */

package org.elasticsearch.xpack.esql.optimizer.rules.logical;

import org.elasticsearch.xpack.esql.core.expression.Expression;
import org.elasticsearch.xpack.esql.core.expression.Expressions;
import org.elasticsearch.xpack.esql.core.expression.Literal;
import org.elasticsearch.xpack.esql.core.type.DataType;
import org.elasticsearch.xpack.esql.expression.predicate.logical.And;
import org.elasticsearch.xpack.esql.expression.predicate.logical.BinaryLogic;
import org.elasticsearch.xpack.esql.expression.predicate.logical.Or;
import org.elasticsearch.xpack.esql.plan.logical.Filter;
import org.elasticsearch.xpack.esql.plan.logical.LogicalPlan;

import java.util.List;

import static org.elasticsearch.xpack.esql.core.expression.Literal.FALSE;
import static org.elasticsearch.xpack.esql.core.expression.Literal.TRUE;

public class PruneFilters extends OptimizerRules.OptimizerRule<Filter> {
    @Override
    protected LogicalPlan rule(Filter filter) {
        Expression condition = foldNullAsFalse(filter.condition());

        if (condition instanceof Literal) {
            if (TRUE.equals(condition)) {
                return filter.child();
            }
            if (FALSE.equals(condition) || Expressions.isGuaranteedNull(condition)) {
                return handleAlwaysFalseFilter(filter);
            }
        }

        if (condition.equals(filter.condition()) == false) {
            return new Filter(filter.source(), filter.child(), condition);
        }
        return filter;
    }

    /**
     * Handles a filter whose condition has been folded to {@code false} or {@code null}.
     * By default, collapses the plan via {@link PruneEmptyPlans#skipPlan}; subclasses may
     * override to preserve plan structure when collapsing is not appropriate (e.g. lookup plans).
     */
    protected LogicalPlan handleAlwaysFalseFilter(Filter filter) {
        return PruneEmptyPlans.skipPlan(filter);
    }

    /**
     * A filter drops a row whose condition is {@code null} just as it drops one whose condition is {@code false}, so a
     * guaranteed {@code null} can be folded as if it were {@code false}: {@code x OR null} becomes {@code x} and
     * {@code x AND null} becomes {@code null}. That only holds where the result reaches the filter through {@code AND}
     * and {@code OR} alone. Under anything else, such as {@code NOT}, {@code null} and {@code false} differ:
     * {@code NOT (x AND null)} is {@code true} where {@code x} is {@code false}. So this only walks down through
     * {@code AND} and {@code OR} from the top of the condition.
     */
    private static Expression foldNullAsFalse(Expression condition) {
        if (condition instanceof BinaryLogic binaryLogic) {
            Expression left = foldNullAsFalse(binaryLogic.left());
            Expression right = foldNullAsFalse(binaryLogic.right());
            boolean nullLeft = Expressions.isGuaranteedNull(left);
            boolean nullRight = Expressions.isGuaranteedNull(right);
            if (binaryLogic instanceof Or) {
                if (nullLeft && nullRight) {
                    return new Literal(binaryLogic.source(), null, DataType.NULL);
                }
                if (nullLeft) {
                    return right;
                }
                if (nullRight) {
                    return left;
                }
            }
            if (binaryLogic instanceof And && (nullLeft || nullRight)) {
                return new Literal(binaryLogic.source(), null, DataType.NULL);
            }
            if (left != binaryLogic.left() || right != binaryLogic.right()) {
                return binaryLogic.replaceChildren(List.of(left, right));
            }
        }
        return condition;
    }

}
