package io.github.springstudent.dekstop.client.squeeze;


import io.github.springstudent.dekstop.client.bean.CaptureTile;

public interface TileCache {

	int getCacheId(CaptureTile tile);

	void add(CaptureTile tile);

	CaptureTile get(int cachedId);

	/**
	 * 只查询缓存中是否存在,不更新访问顺序/命中计数(用于压缩前预估输出缓冲区大小)。
	 */
	boolean contains(int cachedId);

	int size();

	void clear();

	/**
	 * Called once a capture has been processed either in the assisted or in the
	 * assistant side.
	 */
	void onCaptureProcessed();

	void clearHits();

	int getHits();
}
