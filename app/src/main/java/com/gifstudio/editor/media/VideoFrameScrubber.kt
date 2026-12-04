package com.gifstudio.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.media.MediaMetadataRetriever

/**
 * 拖动片段手柄时的实时帧预览：
 * - 连续拖动会产生大量请求，这里只保留**最新**一个时间点（旧请求直接丢弃），避免解码排队导致画面滞后；
 * - 解码在单独线程、共用同一个 MediaMetadataRetriever 实例，拖动时更跟手；
 * - 结果统一回到主线程回调，回调方负责回收上一张 Bitmap。
 */
class VideoFrameScrubber(
    private val ctx: Context,
    private val uri: Uri,
    private val maxEdge: Int = 480
) {
    private val lock = java.lang.Object()
    private var pendingMs: Long = -1L
    private var stopped = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 回调在主线程：参数为请求的时间点与该时间点解码出的画面 */
    var onFrame: ((Long, Bitmap) -> Unit)? = null

    private val worker = Thread({ loop() }, "frame-scrubber").apply {
        isDaemon = true
        start()
    }

    /** 请求某一时刻的画面（反复调用只认最后一次） */
    fun request(timeMs: Long) {
        synchronized(lock) {
            pendingMs = timeMs.coerceAtLeast(0L)
            lock.notifyAll()
        }
    }

    /** 关闭：尽快停止解码线程，之后不再回调 */
    fun release() {
        synchronized(lock) {
            stopped = true
            lock.notifyAll()
        }
        mainHandler.removeCallbacksAndMessages(null)
        onFrame = null
    }

    private fun loop() {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, uri)
        } catch (e: Exception) {
            return
        }
        try {
            while (true) {
                val target: Long
                synchronized(lock) {
                    while (!stopped && pendingMs < 0L) lock.wait()
                    if (stopped) return
                    target = pendingMs
                    pendingMs = -1L
                }
                val bmp = try {
                    val t = target * 1000
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST, maxEdge, maxEdge)
                            ?: retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)
                    } else {
                        retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                } catch (e: Exception) {
                    null
                } ?: continue
                mainHandler.post {
                    val cb = onFrame
                    if (stopped || cb == null) bmp.recycle() else cb.invoke(target, bmp)
                }
            }
        } catch (e: InterruptedException) {
            // 退出
        } finally {
            try { retriever.release() } catch (e: Exception) { }
        }
    }
}