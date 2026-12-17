package io.github.springstudent.dekstop.client.compress;


import io.github.springstudent.dekstop.client.bean.Capture;

public interface DeCompressorEngineListener {
	/**
	 * Called from within a de-compressor engine thread (!)
	 */
	void onDeCompressed(Capture capture, int cacheHits, double compressionRatio);

	/**
	 * 解压单帧失败(损坏帧/与编码端缓存不一致等),由控制端请求一次全量复位帧重新同步。
	 * Called from within a de-compressor engine thread (!)
	 */
	default void onDeCompressError(Throwable error) {
	}
}
