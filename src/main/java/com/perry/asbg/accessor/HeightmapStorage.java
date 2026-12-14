package com.perry.asbg.accessor;

import com.perry.asbg.heightmap.SharedHeightmapStorage;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

public interface HeightmapStorage {
    static long @Nullable [] copySharedData(Heightmap heightmap) {
        return ((HeightmapStorage) heightmap).asbg$copySharedData();
    }

    @Nullable SharedHeightmapStorage asbg$shareStorage(@Nullable SharedHeightmapStorage previous);

    /** Returns an independent packed snapshot, or null to use the vanilla getter and clone. */
    long @Nullable [] asbg$copySharedData();
}
