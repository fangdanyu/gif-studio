package com.gifstudio.editor

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gifstudio.editor.media.ProjectFactory
import com.gifstudio.editor.model.VideoSource
import com.gifstudio.editor.view.GifPreviewView
import com.gifstudio.editor.view.RangeTrimView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 验证「视频直接进编辑 + 编辑器内拖动截取片段」：
 * 1) RangeTrimView 手柄拖动与整体平移的数值换算；
 * 2) 按 VideoSource 重新抽帧，取到的画面确实来自所选区间；
 * 3) 编辑器工具栏的「片段」入口能拉起截取弹窗（截图存证）；
 * 4) 点「整段」后重新抽帧并更新来源区间。
 *
 * 测试视频来自本模块 androidTest/assets/test_trim.mp4（4 秒彩条），
 * 首次使用时复制到应用 cacheDir。
 */
@RunWith(AndroidJUnit4::class)
class VideoTrimTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx get() = InstrumentationRegistry.getInstrumentation().context

    private fun videoFile(): File? {
        val out = File(ctx.cacheDir, "test_trim.mp4")
        if (out.exists() && out.length() > 1000) return out
        return try {
            testCtx.assets.open("test_trim.mp4").use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            if (out.length() > 1000) out else null
        } catch (e: Exception) {
            null
        }
    }

    private fun drag(view: View, fromX: Float, toX: Float, y: Float = 100f) {
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, x: Float, t: Long) = MotionEvent.obtain(t0, t, action, x, y, 0)
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, fromX, t0))
        var step = 1
        while (step <= 8) {
            val x = fromX + (toX - fromX) * step / 8f
            view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x, t0 + step * 16L))
            step++
        }
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, toX, t0 + 160))
    }

    private fun ratioDiff(a: Bitmap, b: Bitmap): Float {
        val w = minOf(a.width, b.width) / 8
        val h = minOf(a.height, b.height) / 8
        if (w <= 0 || h <= 0) return 1f
        var same = 0
        var total = 0
        for (x in 0 until w) {
            for (y in 0 until h) {
                val pa = a.getPixel(x * 8, y * 8)
                val pb = b.getPixel(x * 8, y * 8)
                val d = kotlin.math.abs((pa and 0xFF) - (pb and 0xFF)) +
                    kotlin.math.abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF)) +
                    kotlin.math.abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF))
                if (d > 30) same++
                total++
            }
        }
        return same.toFloat() / total
    }

    // ------------------------------------------------------------------ 1. 控件

    @Test
    fun rangeTrimViewDragsHandlesAndKeepsSpan() {
        val v = RangeTrimView(ctx)
        v.totalMs = 12000
        v.minSpanMs = 300
        v.setRange(0, 3300)
        var start = v.startMs()
        var end = v.endMs()
        v.onRangeChanged = { s, e -> start = s; end = e }

        val w = 720
        val h = 200
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, w, h)

        // 右柄从 27.5% 拖到 80%
        drag(v, 3300f / 12000f * w, 0.8f * w)
        assertEquals("拖动右柄后终点应到 9.6s", 9600.0, end.toDouble(), 350.0)

        // 按住中间平移：跨度不变
        val spanBefore = end - start
        val mid = ((start + end) / 2f) / 12000f * w
        drag(v, mid, mid - w * 0.15f)
        assertEquals("整体平移不应改变片段长度", spanBefore.toDouble(), (end - start).toDouble(), 200.0)
        assertTrue("平移后片段仍需落在视频内", start >= 0 && end <= 12000)

        // 拖左柄超过右柄时不能交叉，至少保留最短片段
        drag(v, start / 12000f * w, w * 0.99f)
        assertTrue("片段长度不小于下限", end - start >= 300)
    }

    // ------------------------------------------------------------------ 2. 抽帧

    @Test
    fun trimExtractsFramesFromRequestedRange() {
        val f = videoFile()
        Assume.assumeTrue("测试视频资源缺失，跳过", f != null)

        val full = ProjectFactory.fromVideo(ctx, Uri.fromFile(f), 0, 1200, 12, 480)
        assertNotNull("应能从视频生成项目", full)
        val p = full!!
        assertTrue("默认片段应约 14 帧，实际 ${p.frameCount}", p.frameCount in 10..16)
        val vs = p.videoSource
        assertNotNull("视频项目必须保留来源信息以便再次截取", vs)
        assertTrue("应读到视频总时长，实际 ${vs!!.totalMs}", vs.totalMs in 3500..4500)

        // 选取 6.0s ~ 10.0s
        val tail = ProjectFactory.fromVideoSource(
            ctx, VideoSource(Uri.fromFile(f).toString(), vs.totalMs, 1500, 3500, 12, 480)
        )
        assertNotNull("重新截取应成功", tail)
        assertTrue("片段应有帧", tail!!.frameCount > 0)

        val d = ratioDiff(p.sourceFrames[0], tail.sourceFrames[0])
        assertTrue("6s 处画面应与开头不同，差异比例 $d", d > 0.05f)

        // 帧要铺满整段：末帧与首帧也应不同
        val dEnd = ratioDiff(tail.sourceFrames[0], tail.sourceFrames.last())
        assertTrue("片段内首末帧应不同，差异比例 $dEnd", dEnd > 0.02f)
    }

    // ------------------------------------------------------------------ 3. 入口

    @Test
    fun editorExposesTrimEntryAndOpensDialog() {
        val f = videoFile()
        Assume.assumeTrue("测试视频资源缺失，跳过", f != null)

        val project = ProjectFactory.fromVideo(ctx, Uri.fromFile(f), 0, 1200, 12, 480)
        assertNotNull(project)
        ProjectHolder.current = GifProjectHolder(project!!)

        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            var chipText: String? = null
            scenario.onActivity { activity ->
                activity.findViewById<GifPreviewView>(R.id.preview).playing = false
                val chip = findText(activity.window.decorView, "片段")
                assertNotNull("编辑器工具栏应有「片段」入口", chip)
                chipText = (chip as TextView).text.toString()
                // 弹窗出现前先留一张编辑页工具条截图（含「片段」入口）
                InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("screencap -p /sdcard/Download/editor_trim_chip.png").close()
                // 展开工具栏前先把底部工具条滚到可见处
                chip.performClick()
            }
            assertEquals("片段", chipText)

            Thread.sleep(3500)
            val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            assertNotNull("应能截屏", shot)
            // 同时用 shell 存一份到 Download，便于 adb 拉取做人工核对
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /sdcard/Download/trim_dialog.png").close()
            Thread.sleep(800)
            val saved = File("/sdcard/Download/trim_dialog.png")
            assertTrue("截取弹窗截图已生成", saved.exists() && saved.length() > 5000)

            // 弹窗可通过返回键关闭，编辑器本身仍在
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(500)
            scenario.onActivity { activity -> assertFalse("关闭弹窗不应退出编辑器", activity.isFinishing) }
        }
        ProjectHolder.current = null
    }

    /**
     * 完整链路：弹窗里点「整段」→ 后台按整段重新抽帧 → 项目帧与来源区间都更新。
     * 用无障碍节点点击按钮，避免依赖屏幕像素坐标。
     */
    @Test
    fun applyingWholeClipReExtractsFrames() {
        val f = videoFile()
        Assume.assumeTrue("测试视频资源缺失，跳过", f != null)

        val project = ProjectFactory.fromVideo(ctx, Uri.fromFile(f), 0, 1200, 12, 480)
        assertNotNull(project)
        ProjectHolder.current = GifProjectHolder(project!!)
        val firstFrameBefore = project.sourceFrames.first().copy(Bitmap.Config.ARGB_8888, false)

        ActivityScenario.launch(EditorActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<GifPreviewView>(R.id.preview).playing = false
                findText(activity.window.decorView, "片段")?.performClick()
            }
            Thread.sleep(2500)

            scenario.onActivity { activity ->
                val dialog = activity.lastTrimDialog
                assertNotNull("弹窗应已创建", dialog)
                activity.runOnUiThread {
                    dialog!!.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
                }
            }

            var updated = false
            // 模拟器抽帧较慢（40 帧可能 30s+），最多等 120 秒
            for (i in 0 until 240) {
                Thread.sleep(500)
                val vs = project.videoSource
                if (vs != null && vs.endMs == vs.totalMs) {
                    updated = true
                    break
                }
            }
            assertTrue("应用整段后片段范围应更新为整段", updated)
            assertTrue("重新抽帧后仍有画面", project.frameCount > 0)
            assertEquals("4s 片段按 12fps 达上限 40 帧", 40, project.frameCount)
            // 整段仍从 0s 开始采样，首帧与原首帧应基本一致（差异 < 25%）
            val diff = ratioDiff(firstFrameBefore, project.sourceFrames.first())
            assertTrue("整段抽帧首帧应仍是 0s 画面，实际差异 $diff", diff < 0.25f)
            scenario.onActivity { activity -> assertFalse("截取完成后不应退出编辑器", activity.isFinishing) }
        }
        ProjectHolder.current = null
    }

    private fun clickByText(text: String): Boolean {
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
            ?: return false
        return clickNode(root, text)
    }

    private fun clickNode(node: android.view.accessibility.AccessibilityNodeInfo, text: String): Boolean {
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) {
            if (node.isClickable && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickNode(child, text)) return true
        }
        return false
    }

    private fun findText(root: View, text: String): View? {
        if (root is TextView && root.text.toString() == text && root.visibility == View.VISIBLE) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findText(root.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }
}


