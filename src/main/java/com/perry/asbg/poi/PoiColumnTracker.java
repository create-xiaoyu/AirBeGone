package com.perry.asbg.poi;

import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.LongConsumer;

/** 原版加载标记和解包完成状态相互独立，只有两者不一致时才需要额外存储。 */
public final class PoiColumnTracker extends LongOpenHashSet {
    private final LongOpenHashSet mismatchedColumns = new LongOpenHashSet();
    private final LongConsumer onUnload;
    private final Runnable onClear;
    private long unloadVersion;

    public static @Nullable PoiColumnTracker forStorage(SectionStorage<?, ?> storage, LongSet loadedChunks) {
        if (!(storage instanceof PoiManager poi) || loadedChunks.getClass() != LongOpenHashSet.class) {
            return null;
        }
        return new PoiColumnTracker(loadedChunks, column -> LithiumPoiColumns.unloaded(poi, column),
                () -> LithiumPoiColumns.clear(poi));
    }

    public PoiColumnTracker(LongCollection loadedColumns, LongConsumer onUnload, Runnable onClear) {
        // 父类的集合构造器会在本类字段初始化前调用 add，必须延后导入已有标记。
        super(loadedColumns.size());
        this.onUnload = Objects.requireNonNull(onUnload);
        this.onClear = Objects.requireNonNull(onClear);
        this.addAll(loadedColumns);
    }

    @Override
    public boolean add(long column) {
        if (!super.add(column)) {
            return false;
        }
        // 同步加载先加标记，此时尚未就绪。异步预取先完成解包，此时两种状态恢复一致。
        if (!this.mismatchedColumns.remove(column)) {
            this.mismatchedColumns.add(column);
        }
        return true;
    }

    public void beginLoad(long column) {
        this.setReady(column, false);
    }

    public void finishLoad(long column) {
        this.setReady(column, true);
    }

    private void setReady(long column, boolean ready) {
        if (this.contains(column) == ready) {
            this.mismatchedColumns.remove(column);
        } else {
            this.mismatchedColumns.add(column);
        }
    }

    public boolean isReady(long column) {
        boolean marked = this.contains(column);
        // 稳态只查询原版集合，加载过渡期才需要检查差异。
        if (this.mismatchedColumns.isEmpty()) {
            return marked;
        }
        return marked != this.mismatchedColumns.contains(column);
    }

    @Override
    public boolean remove(long column) {
        boolean removed = super.remove(column);
        if (removed || this.mismatchedColumns.contains(column)) {
            this.columnRemoved(column);
        }
        return removed;
    }

    @Override
    public @NonNull LongIterator iterator() {
        LongIterator delegate = super.iterator();
        return new LongIterator() {
            private long current;

            @Override
            public boolean hasNext() {
                return delegate.hasNext();
            }

            @Override
            public long nextLong() {
                return this.current = delegate.nextLong();
            }

            @Override
            public void remove() {
                long version = unloadVersion;
                delegate.remove();
                // 处理跨过表尾的键时，fastutil 可能已经通过 remove(long) 通知过卸载。
                if (version == unloadVersion) {
                    columnRemoved(this.current);
                }
            }
        };
    }

    private void columnRemoved(long column) {
        this.mismatchedColumns.remove(column);
        this.unloadVersion++;
        this.onUnload.accept(column);
    }

    @Override
    public void clear() {
        super.clear();
        this.mismatchedColumns.clear();
        this.onClear.run();
    }
}
