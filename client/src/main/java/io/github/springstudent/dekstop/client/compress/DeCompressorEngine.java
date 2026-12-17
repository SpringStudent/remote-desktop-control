package io.github.springstudent.dekstop.client.compress;

import io.github.springstudent.dekstop.client.bean.Capture;
import io.github.springstudent.dekstop.client.bean.Listeners;
import io.github.springstudent.dekstop.client.concurrent.DefaultThreadFactoryEx;
import io.github.springstudent.dekstop.client.concurrent.Executable;
import io.github.springstudent.dekstop.client.squeeze.Compressor;
import io.github.springstudent.dekstop.client.squeeze.NullTileCache;
import io.github.springstudent.dekstop.client.squeeze.RegularTileCache;
import io.github.springstudent.dekstop.client.squeeze.TileCache;
import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.CmdCapture;
import io.github.springstudent.dekstop.common.configuration.CompressorEngineConfiguration;
import io.github.springstudent.dekstop.common.log.Log;
import io.netty.channel.Channel;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class DeCompressorEngine {
	private final Listeners<DeCompressorEngineListener> listeners = new Listeners<>();

	private volatile ThreadPoolExecutor executor;

	/**
	 * 已入队但尚未解压完成的帧数;由网络线程与解压线程共同读写。
	 */
	private final AtomicInteger pendingCaptures = new AtomicInteger();

	/**
	 * 积压到该帧数即停止读取以施加背压,降到一半时恢复读取。
	 */
	private volatile int queueSize;

	/**
	 * 会话代次:stop/start 后旧任务即使仍在运行也不得修改新会话的状态、不得恢复新会话的通道读取。
	 */
	private volatile long generation;

	private volatile TileCache cache;

	/**
	 * 被背压暂停读取的通道集合:不能只恢复"完成帧所在通道",否则通道切换(中转<->P2P)时
	 * 另一个被暂停的通道可能永远收不到恢复。
	 */
	private final Set<Channel> pausedChannels = ConcurrentHashMap.newKeySet();

	public DeCompressorEngine(DeCompressorEngineListener listener) {
		listeners.add(listener);
	}

	public synchronized void start(int queueSize) {
		if (executor != null && !executor.isShutdown()) {
			this.queueSize = queueSize;
			return;
		}
		// THREAD = 1
		//
		// The parallel processing is within the de-compressor itself - here we
		// want
		// to ensure a certain order of processing - if need more than one
		// thread then
		// have a look how the de-compressed data are sent to the GUI (!)

		Log.debug("DeCompressorEngine start");
		this.queueSize = queueSize;
		this.pendingCaptures.set(0);
		this.generation++;
		this.cache = null;
		this.pausedChannels.clear();
		final ThreadPoolExecutor newExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
		newExecutor.setThreadFactory(new DefaultThreadFactoryEx("DeCompressorEngine"));
		this.executor = newExecutor;
	}

	/**
	 * 停止解压线程并恢复被暂停读取的通道,供会话结束/客户端关闭时调用。
	 */
	public synchronized void stop() {
		generation++;
		final ThreadPoolExecutor current = executor;
		executor = null;
		pendingCaptures.set(0);
		cache = null;
		for (Channel channel : pausedChannels) {
			resumeRead(channel);
		}
		pausedChannels.clear();
		if (current != null) {
			current.shutdownNow();
		}
	}

	/**
	 * Should not block as called from the network incoming message thread (!)
	 */
	public synchronized void handleCapture(CmdCapture capture, Channel channel) {
		final ThreadPoolExecutor current = executor;
		final int limit = queueSize;
		if (current == null || current.isShutdown()) {
			Log.debug("DeCompressorEngine not started, drop capture [tile:" + capture.getId() + "]");
			return;
		}
		final long gen = generation;
		if (pendingCaptures.incrementAndGet() > limit) {
			pauseRead(channel);
		}
		try {
			current.execute(new MyExecutable(gen, current, channel, capture));
		} catch (RejectedExecutionException ex) {
			// 引擎已停止/正在停止(不常见)
			Log.debug("DeCompressorEngine rejected capture during shutdown");
			if (gen == generation) {
				pendingCaptures.decrementAndGet();
				resumeAllIfDrained();
			}
		}
	}

	/**
	 * 停止从该通道读取。通道为空(例如单元测试)时静默跳过。
	 */
	private void pauseRead(Channel channel) {
		if (channel == null) {
			return;
		}
		if (channel.config().isAutoRead()) {
			channel.config().setAutoRead(false);
			Log.info("解压队列积压,暂停读取以施加背压");
		}
		pausedChannels.add(channel);
	}

	private static void resumeRead(Channel channel) {
		if (channel != null && !channel.config().isAutoRead()) {
			channel.config().setAutoRead(true);
			Log.info("解压队列已消化,恢复读取");
		}
	}

	private void resumeAllIfDrained() {
		if (pendingCaptures.get() > queueSize / 2) {
			return;
		}
		for (Channel channel : pausedChannels.toArray(new Channel[0])) {
			if (pausedChannels.remove(channel)) {
				resumeRead(channel);
			}
		}
	}

	private class MyExecutable extends Executable {
		private final long taskGeneration;

		private final CmdCapture message;

		private final Channel channel;

		MyExecutable(long taskGeneration, ThreadPoolExecutor ownerExecutor, Channel channel, CmdCapture message) {
			super(ownerExecutor);
			this.taskGeneration = taskGeneration;
			this.channel = channel;
			this.message = message;
		}

		@Override
		protected void execute() throws IOException {
			TileCache localCache = null;
			try {
				if (taskGeneration != generation) {
					return;
				}
				final Compressor compressor = Compressor.get(message.getCompressionMethod(), message.getCompressionConfiguration() != null
						? message.getCompressionConfiguration().getCompressionLevel()
						: Constants.DEFAULT_ZSTD_COMPRESSION_LEVEL);

				final CompressorEngineConfiguration configuration = message.getCompressionConfiguration();
				if (configuration != null) {
					localCache = configuration.useCache()
							? new RegularTileCache(configuration.getCacheMaxSize(), configuration.getCachePurgeSize())
							: new NullTileCache();
					if (taskGeneration == generation) {
						cache = localCache;
					}
					Log.info("De-Compressor engine has been reconfigured [tile:" + message.getId() + "]" + configuration);
				} else {
					localCache = cache;
				}
				if (localCache == null) {
					// 首帧未携带配置(旧版本/异常情况)时兜底,避免 NPE 触发进程退出。
					localCache = new RegularTileCache(Constants.DEFAULT_MAX_SIZE, Constants.DEFAULT_PURGE_SIZE);
					if (taskGeneration == generation) {
						cache = localCache;
					}
					Log.warn("De-Compressor cache missing configuration, fallback to default cache [tile:" + message.getId() + "]");
				}

				localCache.clearHits();

				final Capture capture = compressor.decompress(localCache, message.getPayload());
				if (taskGeneration != generation) {
					return;
				}
				final double ratio = capture
						.computeCompressionRatio(1/* magic-number */ + message.getWireSize());

				fireOnDeCompressed(capture, localCache.getHits(), ratio);
			} catch (Exception e) {
				// 单帧解压失败不能抛给 RunnableEx(那会触发 FatalErrorHandler 退出进程),
				// 而是通知上层(控制端)请求下一帧全量复位。
				Log.error("DeCompressorEngine failed to process capture [tile:" + message.getId() + "]", e);
				if (taskGeneration == generation) {
					fireOnDeCompressError(e);
				}
			} finally {
				if (localCache != null) {
					localCache.onCaptureProcessed();
				}
				if (taskGeneration == generation) {
					if (pendingCaptures.decrementAndGet() <= queueSize / 2) {
						resumeAllIfDrained();
					}
				}
			}
		}

		private void fireOnDeCompressed(Capture capture, int cacheHits, double compressionRatio) {
			listeners.getListeners().forEach(listener -> listener.onDeCompressed(capture, cacheHits, compressionRatio));
		}

		private void fireOnDeCompressError(Throwable error) {
			listeners.getListeners().forEach(listener -> {
				try {
					listener.onDeCompressError(error);
				} catch (Exception e) {
					Log.error("DeCompressorEngine error listener failed", e);
				}
			});
		}
	}
}
