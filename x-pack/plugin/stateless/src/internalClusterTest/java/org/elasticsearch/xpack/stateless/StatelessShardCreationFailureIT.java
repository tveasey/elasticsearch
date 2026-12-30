/*
 * Copyright Elasticsearch B.V. and/or licensed to Elasticsearch B.V. under one
 * or more contributor license agreements. Licensed under the Elastic License
 * 2.0; you may not use this file except in compliance with the Elastic License
 * 2.0.
 */

package org.elasticsearch.xpack.stateless;

import org.apache.lucene.util.SetOnce;
import org.elasticsearch.core.CheckedConsumer;
import org.elasticsearch.env.NodeEnvironment;
import org.elasticsearch.gateway.MetadataStateFormat;
import org.elasticsearch.index.IndexModule;
import org.elasticsearch.index.shard.IndexEventListener;
import org.elasticsearch.index.shard.ShardId;
import org.elasticsearch.plugins.Plugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A shard whose creation fails once its store exists and before the shard is registered with the commit service must fail
 * cleanly, so that the shard can be allocated again.
 */
public class StatelessShardCreationFailureIT extends AbstractStatelessPluginIntegTestCase {

    private static final AtomicBoolean failNextShardStateWrite = new AtomicBoolean();

    /**
     * Makes the shard's constructor fail the way it does when the shard state cannot be written to disk: a file stands where the
     * shard's state directory has to be created. The listener itself never throws, it only prepares the disk, and it removes the
     * file again when the failed shard's store is closed, so that the next attempt succeeds.
     */
    public static class BlockShardStateWritePlugin extends Plugin {
        private final SetOnce<NodeEnvironment> nodeEnvironment = new SetOnce<>();

        @Override
        public Collection<?> createComponents(PluginServices services) {
            nodeEnvironment.set(services.nodeEnvironment());
            return List.of();
        }

        @Override
        public void onIndexModule(IndexModule indexModule) {
            indexModule.addIndexEventListener(new IndexEventListener() {
                @Override
                public void onStoreCreated(ShardId shardId) {
                    if (failNextShardStateWrite.compareAndSet(true, false)) {
                        forEachStateDirectory(shardId, stateDirectory -> {
                            assertFalse("expected a new shard with no state yet", Files.exists(stateDirectory));
                            Files.createFile(stateDirectory);
                        });
                    }
                }

                @Override
                public void onStoreClosed(ShardId shardId) {
                    forEachStateDirectory(shardId, stateDirectory -> {
                        if (Files.isRegularFile(stateDirectory)) {
                            Files.delete(stateDirectory);
                        }
                    });
                }

                private void forEachStateDirectory(ShardId shardId, CheckedConsumer<Path, IOException> consumer) {
                    try {
                        for (Path shardPath : nodeEnvironment.get().availableShardPaths(shardId)) {
                            consumer.accept(shardPath.resolve(MetadataStateFormat.STATE_DIR_NAME));
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            });
        }
    }

    @Override
    protected Collection<Class<? extends Plugin>> nodePlugins() {
        final var plugins = new ArrayList<>(super.nodePlugins());
        plugins.add(BlockShardStateWritePlugin.class);
        return plugins;
    }

    public void testShardCreationFailsWritingShardState() {
        startMasterAndIndexNode();
        failNextShardStateWrite.set(true);
        createIndex("test", 1, 0);
        ensureGreen("test");
        assertFalse("the first attempt to create the shard must have been made to fail", failNextShardStateWrite.get());
    }
}
