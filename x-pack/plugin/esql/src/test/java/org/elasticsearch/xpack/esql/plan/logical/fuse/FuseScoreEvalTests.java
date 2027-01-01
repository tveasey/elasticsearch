/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the Elastic License
 * 2.0; you may not use this file except in compliance with the Elastic License
 * 2.0.
 */

package org.elasticsearch.xpack.esql.plan.logical.fuse;

import org.elasticsearch.test.ESTestCase;
import org.elasticsearch.xpack.esql.core.expression.Attribute;
import org.elasticsearch.xpack.esql.core.expression.ReferenceAttribute;
import org.elasticsearch.xpack.esql.core.tree.Source;
import org.elasticsearch.xpack.esql.core.type.DataType;
import org.elasticsearch.xpack.esql.plan.logical.LogicalPlan;
import org.elasticsearch.xpack.esql.plan.logical.local.EmptyLocalSupplier;
import org.elasticsearch.xpack.esql.plan.logical.local.LocalRelation;

import java.util.List;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;

public class FuseScoreEvalTests extends ESTestCase {

    private final Attribute score = new ReferenceAttribute(Source.EMPTY, "_score", DataType.DOUBLE);
    private final Attribute fork = new ReferenceAttribute(Source.EMPTY, "_fork", DataType.KEYWORD);
    private final Attribute other = new ReferenceAttribute(Source.EMPTY, "other", DataType.KEYWORD);
    private final LogicalPlan child = new LocalRelation(Source.EMPTY, List.of(score, fork, other), EmptyLocalSupplier.EMPTY);

    public void testEqualsComparesDiscriminator() {
        var a = new FuseScoreEval(Source.EMPTY, child, score, fork, Fuse.FuseType.RRF, null);
        var b = new FuseScoreEval(Source.EMPTY, child, score, other, Fuse.FuseType.RRF, null);
        assertThat(a, not(equalTo(b)));
    }

    public void testEqualsComparesFuseType() {
        var a = new FuseScoreEval(Source.EMPTY, child, score, fork, Fuse.FuseType.RRF, null);
        var b = new FuseScoreEval(Source.EMPTY, child, score, fork, Fuse.FuseType.LINEAR, null);
        assertThat(a, not(equalTo(b)));
    }

    /**
     * Rules rewrite attribute references with the tree transforms, which keep the original node when the rewritten one is equal to it.
     */
    public void testRewrittenDiscriminatorIsKeptByTreeTransform() {
        var plan = new FuseScoreEval(Source.EMPTY, child, score, fork, Fuse.FuseType.RRF, null);
        var rewritten = (FuseScoreEval) plan.transformExpressionsDown(Attribute.class, a -> a == fork ? other : a);
        assertThat(rewritten.discriminator(), sameInstance(other));
    }
}
