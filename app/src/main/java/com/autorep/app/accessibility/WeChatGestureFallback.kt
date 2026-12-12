package com.autorep.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import com.autorep.app.engine.DebugLogStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * 针对微信 8.0.52+ / Android 15-16 屏蔽第三方无障碍节点树（ch=0, totalNodes=1）时的降级发送驱动：
 * 1. 通过 AccessibilityWindowInfo.TYPE_INPUT_METHOD 精准读取软键盘顶部坐标
 * 2. 通过剪贴板 + dispatchGesture 长按粘贴填入文字
 * 3. 通过 AccessibilityService.takeScreenshot() 像素定位右下角微信绿「发送」按钮并点击
 */
object WeChatGestureFallback {

    suspend fun sendTextViaGestureFallback(
        service: AccessibilityService,
        text: String,
        autoClickSend: Boolean,
        isCancelled: () -> Boolean
    ): Result<Unit> = runCatching {
        if (isCancelled()) return@runCatching

        val dm = service.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val density = dm.density

        DebugLogStore.log("降级驱动", "微信节点树被系统屏蔽(ch=0)，启用剪贴板+手势降级方案")

        // 1. 先写入系统剪贴板
        val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("autorep_msg", text))

        // 2. 先检测当前软键盘是否已经弹出；未弹出时再点击底部输入栏唤起
        var imeTop = findImeTopNow(service)
        val bottomBarY = screenH * 0.935f
        val inputCenterX = screenW * 0.42f
        if (imeTop == null) {
            performTap(service, inputCenterX, bottomBarY)
            imeTop = waitForImeTop(service, timeoutMs = 1100L, isCancelled = isCancelled)
            if (imeTop == null && !isCancelled()) {
                // 若当前可能处于“按住 说话”语音模式，尝试点一次左下角切换键盘按钮后再点输入框
                DebugLogStore.log("降级驱动", "未检测到键盘弹出，尝试点击左下角切换文字键盘")
                performTap(service, screenW * 0.085f, bottomBarY)
                delay(320)
                performTap(service, inputCenterX, bottomBarY)
                imeTop = waitForImeTop(service, timeoutMs = 1100L, isCancelled = isCancelled)
            }
        }

        if (isCancelled()) return@runCatching

        val inputY = if (imeTop != null && imeTop in (screenH * 0.30f).toInt()..(screenH * 0.92f).toInt()) {
            (imeTop - dp(26, density)).toFloat()
        } else {
            (screenH - dp(52, density)).toFloat()
        }
        val pressX = screenW * 0.34f
        DebugLogStore.log("降级驱动", "输入栏定位 imeTop=$imeTop, press=($pressX, $inputY)")

        // 3. 长按输入框弹出“粘贴”菜单并点击粘贴（若首次未触发绿色发送按钮，微调高度重试一次）
        performLongPress(service, pressX, inputY, durationMs = 680L)
        delay(340)
        if (isCancelled()) return@runCatching

        performTap(service, pressX, (inputY - dp(48, density)).coerceAtLeast(dp(60, density).toFloat()))
        delay(420)
        if (isCancelled()) return@runCatching

        val bandTop = (inputY - dp(32, density)).toInt().coerceAtLeast(0)
        val bandBottom = (imeTop ?: (screenH - dp(12, density))).coerceAtMost(screenH)
        var sendPoint = findGreenSendButtonByScreenshot(
            service = service,
            searchLeft = (screenW * 0.74f).toInt(),
            searchRight = (screenW * 0.99f).toInt(),
            searchTop = bandTop,
            searchBottom = bandBottom
        )

        if (sendPoint == null && !isCancelled()) {
            DebugLogStore.log("降级驱动", "首次粘贴后未见发送按钮，微调粘贴坐标(-58dp)重试")
            performLongPress(service, pressX, inputY, durationMs = 680L)
            delay(320)
            performTap(service, pressX, (inputY - dp(58, density)).coerceAtLeast(dp(60, density).toFloat()))
            delay(420)
            sendPoint = findGreenSendButtonByScreenshot(
                service = service,
                searchLeft = (screenW * 0.74f).toInt(),
                searchRight = (screenW * 0.99f).toInt(),
                searchTop = bandTop,
                searchBottom = bandBottom
            )
        }

        if (!autoClickSend) {
            DebugLogStore.log("降级驱动", "已粘贴到输入框（安全模式不自动点发送）")
            return@runCatching
        }

        if (sendPoint != null) {
            DebugLogStore.log("降级驱动", "识别到绿色发送按钮坐标=(${sendPoint.first}, ${sendPoint.second})，执行点击")
            performTap(service, sendPoint.first, sendPoint.second)
            delay(250)
        } else {
            val fallbackSendX = screenW * 0.91f
            DebugLogStore.log("降级驱动", "未识别到绿色像素块，使用右下角兜底坐标=($fallbackSendX, $inputY)")
            performTap(service, fallbackSendX, inputY)
        }
    }

    private fun findImeTopNow(service: AccessibilityService): Int? {
        val rect = Rect()
        val wins = runCatching { service.windows }.getOrNull().orEmpty()
        for (win in wins) {
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                win.getBoundsInScreen(rect)
                if (rect.height() > 120 && rect.top > 100) {
                    return rect.top
                }
            }
        }
        return null
    }

    private suspend fun waitForImeTop(
        service: AccessibilityService,
        timeoutMs: Long,
        isCancelled: () -> Boolean
    ): Int? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            findImeTopNow(service)?.let { return it }
            delay(120)
        }
        return null
    }

    private suspend fun findGreenSendButtonByScreenshot(
        service: AccessibilityService,
        searchLeft: Int,
        searchRight: Int,
        searchTop: Int,
        searchBottom: Int
    ): Pair<Float, Float>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val bitmap = takeScreenBitmap(service) ?: return null
        return try {
            val left = searchLeft.coerceIn(0, bitmap.width - 1)
            val right = searchRight.coerceIn(left + 1, bitmap.width)
            val top = searchTop.coerceIn(0, bitmap.height - 1)
            val bottom = searchBottom.coerceIn(top + 1, bitmap.height)

            var sumX = 0L
            var sumY = 0L
            var hits = 0
            // 隔 2 像素采样提速，耗时 < 5ms
            var y = top
            while (y < bottom) {
                var x = left
                while (x < right) {
                    val px = bitmap.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    // 微信发送绿 #07C160：G 明显高于 R 与 B
                    if (g > 135 && (g - max(r, b)) > 48) {
                        sumX += x
                        sumY += y
                        hits++
                    }
                    x += 2
                }
                y += 2
            }
            if (hits >= 30) {
                (sumX.toFloat() / hits) to (sumY.toFloat() / hits)
            } else {
                null
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun takeScreenBitmap(service: AccessibilityService): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            runCatching {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val copied = runCatching {
                                val hw = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                hw?.recycle()
                                sw
                            }.getOrNull()
                            runCatching { screenshot.hardwareBuffer.close() }
                            if (cont.isActive) cont.resume(copied)
                        }

                        override fun onFailure(errorCode: Int) {
                            DebugLogStore.log("降级驱动", "takeScreenshot 失败 code=$errorCode", isError = true)
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }.onFailure { err ->
                DebugLogStore.log("降级驱动", "takeScreenshot 异常: ${err.message}", isError = true)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private suspend fun performTap(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long = 55L
    ): Boolean = dispatchPathGesture(service, x, y, durationMs)

    private suspend fun performLongPress(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long = 680L
    ): Boolean = dispatchPathGesture(service, x, y, durationMs)

    private suspend fun dispatchPathGesture(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!ok && cont.isActive) {
            cont.resume(false)
        }
    }

    private fun dp(value: Int, density: Float): Int =
        (value * density + 0.5f).toInt()
}
