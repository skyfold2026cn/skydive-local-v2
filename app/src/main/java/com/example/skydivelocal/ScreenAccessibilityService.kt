package com.example.skydivelocal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

class ScreenAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ScreenAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AgentBus.updateState("无障碍服务已连接")
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun dumpUi(): String {
        val root = rootInActiveWindow ?: return "无活动窗口"
        val sb = StringBuilder()
        appendNode(root, sb, 0)
        return if (sb.length > 1600) sb.substring(0, 1600) else sb.toString()
    }

    private fun appendNode(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 14 || sb.length > 1600) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val id = node.viewIdResourceName.orEmpty()
        if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty()) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            sb.append("  ".repeat(depth))
            if (text.isNotEmpty()) sb.append("t=\"$text\" ")
            if (desc.isNotEmpty()) sb.append("d=\"$desc\" ")
            if (id.isNotEmpty()) sb.append("id=\"$id\" ")
            if (node.isClickable) sb.append("click=1 ")
            if (node.isEditable) sb.append("edit=1 ")
            sb.append("b=[${rect.left},${rect.top},${rect.right},${rect.bottom}]\n")
        }
        for (i in 0 until node.childCount) {
            appendNode(node.getChild(i), sb, depth + 1)
        }
    }

    fun executeAction(action: JSONObject): String {
        val type = action.optString("action")
        return when (type) {
            "tap_text" -> {
                val q = action.optString("text")
                val n = findByText(rootInActiveWindow, q)
                if (n == null) "没找到文字:$q" else { clickNode(n); "ok" }
            }
            "tap_id" -> {
                val q = action.optString("viewId")
                val n = findById(rootInActiveWindow, q)
                if (n == null) "没找到控件:$q" else { clickNode(n); "ok" }
            }
            "tap_xy" -> { tap(action.optInt("x"), action.optInt("y")); "ok" }
            "swipe" -> {
                swipe(
                    action.optInt("x1"), action.optInt("y1"),
                    action.optInt("x2"), action.optInt("y2"),
                    action.optLong("ms", 300)
                )
                "ok"
            }
            "input_text" -> inputText(action.optString("text"))
            "back" -> { performGlobalAction(GLOBAL_ACTION_BACK); "ok" }
            "home" -> { performGlobalAction(GLOBAL_ACTION_HOME); "ok" }
            "recents" -> { performGlobalAction(GLOBAL_ACTION_RECENTS); "ok" }
            "open_app" -> openAppByName(action.optString("name"), action.optString("packageName"))
            "wait" -> { Thread.sleep(action.optLong("ms", 800).coerceIn(200, 5000)); "ok" }
            "done" -> "done"
            else -> "未知动作:$type"
        }
    }

    private fun findByText(node: AccessibilityNodeInfo?, query: String, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 14 || query.isBlank()) return null
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.contains(query, true) || desc.contains(query, true)) return node
        for (i in 0 until node.childCount) {
            val r = findByText(node.getChild(i), query, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun findById(node: AccessibilityNodeInfo?, query: String, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 14 || query.isBlank()) return null
        val id = node.viewIdResourceName.orEmpty()
        if (id.contains(query, true)) return node
        for (i in 0 until node.childCount) {
            val r = findById(node.getChild(i), query, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        if (node.isClickable) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        tap(rect.centerX(), rect.centerY())
    }

    private fun tap(x: Int, y: Int) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(50, 5000))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun inputText(text: String): String {
        val root = rootInActiveWindow ?: return "无活动窗口"
        var focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focus == null || !focus.isEditable) focus = findEditable(root)
        if (focus == null) return "没找到输入框"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok" else "输入失败"
    }

    private fun findEditable(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 14) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val r = findEditable(node.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun openAppByName(name: String, packageName: String): String {
        if (packageName.isNotBlank()) {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                return "ok"
            }
        }
        if (name.isBlank()) return "应用名为空"
        val main = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val list: List<ResolveInfo> = packageManager.queryIntentActivities(main, 0)
        var target: ResolveInfo? = null
        for (ri in list) {
            val label = ri.loadLabel(packageManager).toString()
            val pkg = ri.activityInfo.packageName
            if (label.contains(name, true) || pkg.contains(name, true)) {
                target = ri
                break
            }
        }
        if (target == null) return "没找到应用:$name"
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(target.activityInfo.packageName, target.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return "ok"
    }
}
