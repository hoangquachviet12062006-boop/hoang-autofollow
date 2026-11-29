package com.hoangtool.autofollow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class FollowAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: FollowAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun performSmartInteraction(
        jobType: String,
        taskUrl: String,
        fallbackX: Float,
        fallbackY: Float,
        onDone: (String) -> Unit
    ) {
        val normType = jobType.lowercase()
        val normUrl = taskUrl.lowercase()

        if (normType.contains("live") || normUrl.contains("/live")) {
            tapSequence(
                listOf(
                    Pair(fallbackX, fallbackY),
                    Pair(fallbackX, fallbackY),
                    Pair(fallbackX, fallbackY)
                ),
                320L
            ) { ok ->
                onDone(
                    if (ok) "Đã chạm LIVE 3 lần tại (${fallbackX.toInt()}, ${fallbackY.toInt()})"
                    else "Lỗi chạm LIVE tại (${fallbackX.toInt()}, ${fallbackY.toInt()})"
                )
            }
            return
        }

        val keywords = if (normType.contains("like") || normType.contains("tim")) {
            listOf("like", "thích")
        } else {
            listOf("follow", "theo dõi")
        }

        val targetNode = findClickableNodeByText(rootInActiveWindow, keywords)
        if (targetNode != null) {
            val rect = Rect()
            targetNode.getBoundsInScreen(rect)
            val clicked = targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                onDone("Đã bấm nút [${targetNode.text}] tại (${rect.centerX()}, ${rect.centerY()})")
                return
            }
        }

        tapAt(fallbackX, fallbackY) { ok ->
            val label = if (normType.contains("like") || normType.contains("tim")) "LIKE" else "FOLLOW"
            onDone(
                if (ok) "Đã chạm $label tại (${fallbackX.toInt()}, ${fallbackY.toInt()})"
                else "Lỗi chạm $label tại (${fallbackX.toInt()}, ${fallbackY.toInt()})"
            )
        }
    }

    private fun findClickableNodeByText(root: AccessibilityNodeInfo?, keywords: List<String>): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val candidate = if (text.isNotEmpty()) text else desc

            if (candidate.isNotEmpty() && keywords.any { kw -> candidate == kw || candidate.startsWith("$kw ") }) {
                var cur: AccessibilityNodeInfo? = node
                while (cur != null) {
                    if (cur.isClickable && cur.isEnabled) {
                        return cur
                    }
                    cur = cur.parent
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    fun tapAt(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null) {
        val path = Path().apply {
            moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L))
            .build()

        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            null
        )
        if (!dispatched) {
            onResult?.invoke(false)
        }
    }

    private fun tapSequence(
        points: List<Pair<Float, Float>>,
        intervalMs: Long,
        onComplete: (Boolean) -> Unit
    ) {
        fun step(index: Int, anySuccess: Boolean) {
            if (index >= points.size) {
                onComplete(anySuccess)
                return
            }
            val (px, py) = points[index]
            tapAt(px, py) { ok ->
                mainHandler.postDelayed({
                    step(index + 1, anySuccess || ok)
                }, intervalMs)
            }
        }
        step(0, false)
    }
}
