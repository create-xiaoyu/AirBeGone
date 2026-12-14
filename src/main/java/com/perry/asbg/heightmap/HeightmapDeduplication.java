package com.perry.asbg.heightmap;

import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import com.perry.asbg.accessor.HeightmapStorage;
import com.perry.asbg.section.ASBGSectionManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

public final class HeightmapDeduplication {
    private static final Interner<SharedHeightmapStorage> POOL = Interners.newWeakInterner();

    private HeightmapDeduplication() {
    }

    /** Called after the heightmaps of a newly initialized full chunk are populated. */
    public static void shareHeightmaps(LevelChunk chunk) {
        if (!ASBGSectionManager.isEnabled() || !(chunk.getLevel() instanceof ServerLevel)) {
            return;
        }
        // 仅在本次区块遍历中保留上一个结果，不延长弱池中高度图的生命周期。
        SharedHeightmapStorage previous = null;
        for (var entry : chunk.getHeightmaps()) {
            Heightmap heightmap = entry.getValue();
            if (entry.getKey().keepAfterWorldgen() && heightmap.getClass() == Heightmap.class) {
                previous = ((HeightmapStorage) heightmap).asbg$shareStorage(previous);
            }
        }
    }

    public static SharedHeightmapStorage intern(SimpleBitStorage source) {
        return POOL.intern(new SharedHeightmapStorage(source));
    }

    public static SharedHeightmapStorage intern(SimpleBitStorage source, @Nullable SharedHeightmapStorage previous) {
        // 同一区块中相邻的高度图经常完全相同，命中时省去临时快照、哈希和弱池访问。
        return previous != null && previous.matches(source) ? previous : intern(source);
    }
}
