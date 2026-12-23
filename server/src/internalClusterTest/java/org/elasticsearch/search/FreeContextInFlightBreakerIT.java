/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the "Elastic License
 * 2.0", the "GNU Affero General Public License v3.0 only", and the "Server Side
 * Public License v 1"; you may not use this file except in compliance with, at
 * your election, the "Elastic License 2.0", the "GNU Affero General Public
 * License v3.0 only", or the "Server Side Public License, v 1".
 */

package org.elasticsearch.search;

import org.elasticsearch.action.search.ClearScrollRequest;
import org.elasticsearch.action.search.ClosePointInTimeRequest;
import org.elasticsearch.action.search.OpenPointInTimeRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.action.search.TransportClearScrollAction;
import org.elasticsearch.action.search.TransportClosePointInTimeAction;
import org.elasticsearch.action.search.TransportOpenPointInTimeAction;
import org.elasticsearch.client.internal.Client;
import org.elasticsearch.common.breaker.CircuitBreaker;
import org.elasticsearch.common.bytes.BytesReference;
import org.elasticsearch.common.settings.Settings;
import org.elasticsearch.core.TimeValue;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.indices.breaker.CircuitBreakerService;
import org.elasticsearch.test.ESIntegTestCase;

import java.util.concurrent.TimeUnit;

import static org.elasticsearch.cluster.metadata.IndexMetadata.SETTING_NUMBER_OF_REPLICAS;
import static org.elasticsearch.cluster.metadata.IndexMetadata.SETTING_NUMBER_OF_SHARDS;
import static org.hamcrest.Matchers.equalTo;

/**
 * A data node whose in-flight requests breaker is over its limit must still accept the requests that free its search contexts: they are
 * tiny, and freeing a context is how the node gets resources back.
 */
@ESIntegTestCase.ClusterScope(scope = ESIntegTestCase.Scope.TEST, numDataNodes = 0, numClientNodes = 0)
public class FreeContextInFlightBreakerIT extends ESIntegTestCase {

    private String dataNode;
    private Client coordinator;

    private void startCluster() {
        internalCluster().startMasterOnlyNode();
        dataNode = internalCluster().startDataOnlyNode();
        coordinator = client(internalCluster().startCoordinatingOnlyNode(Settings.EMPTY));
        createIndex("test", Settings.builder().put(SETTING_NUMBER_OF_SHARDS, 1).put(SETTING_NUMBER_OF_REPLICAS, 0).build());
        for (int i = 0; i < 5; i++) {
            prepareIndex("test").setId(Integer.toString(i)).setSource("field", i).get();
        }
        refresh("test");
    }

    private SearchService searchService() {
        return internalCluster().getInstance(SearchService.class, dataNode);
    }

    /**
     * Runs {@code free} while the data node's in-flight requests breaker is over its limit, and expects its contexts to be gone.
     */
    private void assertFreedWhileBreakerIsTripped(Runnable free) throws Exception {
        assertThat(searchService().getActiveContexts(), equalTo(1));
        final CircuitBreaker inFlight = internalCluster().getInstance(CircuitBreakerService.class, dataNode)
            .getBreaker(CircuitBreaker.IN_FLIGHT_REQUESTS);
        assumeTrue("needs a real in-flight requests breaker", inFlight.getLimit() > 0);
        final long held = inFlight.getLimit();
        final long trippedBefore = inFlight.getTrippedCount();
        inFlight.addWithoutBreaking(held);
        try {
            free.run();
            try {
                assertBusy(() -> assertThat(searchService().getActiveContexts(), equalTo(0)), 10, TimeUnit.SECONDS);
            } catch (AssertionError e) {
                throw new AssertionError(
                    "context not freed; breaker tripped [" + (inFlight.getTrippedCount() - trippedBefore) + "] times",
                    e
                );
            }
        } finally {
            inFlight.addWithoutBreaking(-held);
            searchService().freeAllScrollContexts();
        }
    }

    public void testClosePointInTime() throws Exception {
        startCluster();
        final BytesReference pitId = coordinator.execute(
            TransportOpenPointInTimeAction.TYPE,
            new OpenPointInTimeRequest("test").keepAlive(TimeValue.timeValueMinutes(5))
        ).actionGet().getPointInTimeId();
        try {
            assertFreedWhileBreakerIsTripped(
                () -> coordinator.execute(TransportClosePointInTimeAction.TYPE, new ClosePointInTimeRequest(pitId)).actionGet()
            );
        } finally {
            coordinator.execute(TransportClosePointInTimeAction.TYPE, new ClosePointInTimeRequest(pitId)).actionGet();
        }
    }

    private String openScroll() {
        final SearchResponse response = coordinator.prepareSearch("test")
            .setQuery(QueryBuilders.matchAllQuery())
            .setSize(1)
            .setScroll(TimeValue.timeValueMinutes(5))
            .get();
        try {
            return response.getScrollId();
        } finally {
            response.decRef();
        }
    }

    public void testClearScroll() throws Exception {
        startCluster();
        final ClearScrollRequest request = new ClearScrollRequest();
        request.addScrollId(openScroll());
        assertFreedWhileBreakerIsTripped(() -> coordinator.execute(TransportClearScrollAction.TYPE, request).actionGet());
    }

    public void testClearAllScrolls() throws Exception {
        startCluster();
        openScroll();
        final ClearScrollRequest request = new ClearScrollRequest();
        request.addScrollId("_all");
        assertFreedWhileBreakerIsTripped(() -> coordinator.execute(TransportClearScrollAction.TYPE, request).actionGet());
    }
}
