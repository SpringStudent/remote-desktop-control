package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.client.bean.CaptureTile;
import io.github.springstudent.dekstop.common.log.Log;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public class RegularTileCache implements TileCache {

    /**
     * 访问顺序的 LinkedHashMap:get 命中会把节点移动到尾部,清理时从头(最久未使用)淘汰,
     * 同时避免原来每次命中都往 LRU 链表追加重复节点导致的无界内存增长。
     */
    private final LinkedHashMap<Integer, CaptureTile> tiles = new LinkedHashMap<>(16, 0.75f, true);

    private final int maxSize;

    private final int purgeSize;

    private int hits;

    public RegularTileCache(int maxSize, int purgeSize) {
        this.maxSize = Math.max(1, maxSize);
        this.purgeSize = Math.max(0, Math.min(purgeSize, this.maxSize));
        Log.info("Regular cache created [MAX:" + this.maxSize + "][PURGE:" + this.purgeSize + "]");
    }

    @Override
    public int getCacheId(CaptureTile tile) {
        final long cs = tile.getChecksum();
        return (int) cs;
    }

    @Override
    public void add(CaptureTile tile) {
        if (tiles.size() < maxSize) {
            final Integer cacheId = getCacheId(tile);
            tiles.put(cacheId, tile);
        }
    }

    @Override
    public CaptureTile get(int cacheId) {
        final CaptureTile tile = tiles.get(cacheId);
        if (tile != null) {
            ++hits;
            return tile;
        }
        return CaptureTile.MISSING;
    }

    @Override
    public boolean contains(int cacheId) {
        return tiles.containsKey(cacheId);
    }

    @Override
    public int size() {
        return tiles.size();
    }

    @Override
    public void clear() {
        Log.debug("Clearing the cache...");
        tiles.clear();
    }

    /**
     * Called once a capture has been processed either in the assisted or in the
     * assistant side.
     * <p/>
     * Opportunity to remove oldest entries; not done during the processing of a
     * capture to keep references to cached tiles in the network messages
     * consistent - easier to debug this way I guess ...
     */
    @Override
    public void onCaptureProcessed() {
        if (!tiles.isEmpty() && tiles.size() >= maxSize) {
            Log.info("Purging the cache...");
            final Iterator<Map.Entry<Integer, CaptureTile>> iterator = tiles.entrySet().iterator();
            while (tiles.size() > purgeSize && iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }

    @Override
    public void clearHits() {
        hits = 0;
    }

    @Override
    public int getHits() {
        return hits;
    }
}
