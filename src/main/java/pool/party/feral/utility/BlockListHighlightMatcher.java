package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.block.state.BlockState;
import pool.party.feral.module.setting.impl.BlockListSetting;

final class BlockListHighlightMatcher {
    private final BlockListSetting setting;
    private Map<Block, MetadataRules> matcherBlocks;
    private List<String> lastBlocks;

    BlockListHighlightMatcher(BlockListSetting setting) {
        this.setting = setting;
        this.rebuildMatcher();
    }

    void beginScanPass() {
        if (!this.setting.getBlocks().equals(this.lastBlocks)) {
            this.rebuildMatcher();
        }
    }

    boolean isActive() {
        return !this.setting.getBlocks().isEmpty();
    }

    boolean matchesBlock(BlockState state) {
        if (state == null) {
            return false;
        }

        Block block = state.getBlock();
        if (block == null) {
            return false;
        }

        MetadataRules rules = this.matcherBlocks.get(block);
        return rules != null && (rules.allMetadata || rules.matches(block.getMetadataFromState(state)));
    }

    private void rebuildMatcher() {
        List<String> blocks = this.setting.getBlocks();
        this.lastBlocks = new ArrayList<>(blocks);
        this.matcherBlocks = new IdentityHashMap<>();

        Map<String, Block> registryBlocks = new HashMap<>();
        for (Object entry : Block.REGISTRY) {
            Block block = (Block) entry;
            Object key = Block.REGISTRY.getKey(block);
            if (key != null) {
                registryBlocks.put(key.toString(), block);
            }
        }

        for (String id : blocks) {
            String base = id;
            boolean allMetadata = true;
            int meta = 0;
            if (id.endsWith(":*")) {
                base = id.substring(0, id.length() - 2);
            } else if (!registryBlocks.containsKey(id)) {
                int separator = id.lastIndexOf(':');
                if (separator < 0) {
                    continue;
                }
                base = id.substring(0, separator);
                String metaString = id.substring(separator + 1);
                try {
                    meta = Integer.parseInt(metaString);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (meta == 0 || !Integer.toString(meta).equals(metaString)) {
                    continue;
                }
                allMetadata = false;
            }
            Block block = registryBlocks.get(base);
            if (block != null) {
                MetadataRules rules = this.matcherBlocks.get(block);
                if (rules == null) {
                    rules = new MetadataRules();
                    this.matcherBlocks.put(block, rules);
                }
                if (allMetadata) {
                    rules.allMetadata = true;
                } else {
                    rules.add(meta);
                }
            }
        }
    }

    private static final class MetadataRules {
        private boolean allMetadata;
        private int[] metadata = new int[0];

        private void add(int meta) {
            this.metadata = Arrays.copyOf(this.metadata, this.metadata.length + 1);
            this.metadata[this.metadata.length - 1] = meta;
        }

        private boolean matches(int meta) {
            for (int accepted : this.metadata) {
                if (accepted == meta) {
                    return true;
                }
            }
            return false;
        }
    }
}
