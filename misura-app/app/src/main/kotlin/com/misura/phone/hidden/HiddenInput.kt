package com.misura.phone.hidden

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Taps and types on the hidden display only. Typing sets the field's text directly, so no keyboard opens.
 * Nothing is done while a permission question is up there ([ScreenReader.permissionQuestion]): Misura never answers one; only Back closes it.
 */
object HiddenInput {
    /** True = done, false = not done, null = taken but never confirmed: it may have landed. */
    suspend fun tap(s: DisplaySession, x: Int, y: Int): Boolean? {
        require(s.displayId != 0) { "display 0 is the main screen" }
        if (ScreenReader.permissionQuestion(s.displayId)) return false
        val svc = MisuraAccessibility.instance ?: return false
        val g = GestureDescription.Builder().setDisplayId(s.displayId)
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 0, 60)).build()
        return gesture(svc, g, 60)
    }

    /** Sets an editable field's text, then reads it back; true only on an exact match. */
    suspend fun setText(s: DisplaySession, viewId: String, text: String): Boolean {
        require(s.displayId != 0) { "display 0 is the main screen" }
        if (ScreenReader.permissionQuestion(s.displayId)) return false
        val node = ScreenReader.root(s.displayId)?.findAccessibilityNodeInfosByViewId(viewId)?.firstOrNull { it.isEditable } ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        repeat(10) { if (node.refresh() && node.text?.toString() == text) return true; delay(50) }
        return false
    }

    /**
     * Puts text in the editable field at exactly these bounds (how [UseApp] names a field it saw). With [paste] (content: a note, a message)
     * the text goes in as a paste, an edit the app itself makes, because some apps ignore text set from outside: Google Keep showed the
     * words and then saved an empty note (phone, 20 Dec). The paste goes through the clipboard (marked sensitive), so it replaces what the
     * owner last copied. Searches and clearing still set the text directly. Paste refused or not read back exactly: set it directly.
     */
    suspend fun setTextAt(s: DisplaySession, bounds: IntArray, text: String, paste: Boolean = false): Boolean {
        require(s.displayId != 0) { "display 0 is the main screen" }
        if (ScreenReader.permissionQuestion(s.displayId)) return false
        val want = android.graphics.Rect(bounds[0], bounds[1], bounds[2], bounds[3])
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (n.isEditable && android.graphics.Rect().also { n.getBoundsInScreen(it) } == want) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c)?.let { return it } }
            return null
        }
        val node = ScreenReader.root(s.displayId)?.let(::find) ?: return false
        // Typing puts focus in the field, as a finger would: Enter then goes where the words are (UseApp's Enter gate needs a focused field).
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (paste && text.isNotEmpty() && paste(node, text)) return true
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** What Misura last put on the clipboard to paste: never mistaken for something the owner copied (shortcut capture). */
    @Volatile var pasted: String? = null
        private set

    private suspend fun paste(node: AccessibilityNodeInfo, text: String): Boolean {
        val svc = MisuraAccessibility.instance ?: return false
        val clip = android.content.ClipData.newPlainText("Misura", text).apply {
            description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        val set = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { svc.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip) } }.isSuccess
        if (!set) return false
        pasted = text
        // Text already there (not the hint) is selected first, so the paste replaces it; if it can't be selected, set the text instead.
        val there = if (node.isShowingHintText) 0 else node.text?.length ?: 0
        if (there > 0 && !node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, there) })) return false
        if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return false
        repeat(10) { if (node.refresh() && node.text?.toString() == text) return true; delay(50) }
        return false
    }

    /** As [tap]: null = never confirmed. */
    suspend fun swipe(s: DisplaySession, x1: Int, y1: Int, x2: Int, y2: Int): Boolean? {
        require(s.displayId != 0) { "display 0 is the main screen" }
        if (ScreenReader.permissionQuestion(s.displayId)) return false
        val svc = MisuraAccessibility.instance ?: return false
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        val g = GestureDescription.Builder().setDisplayId(s.displayId).addStroke(GestureDescription.StrokeDescription(path, 0, 300)).build()
        return gesture(svc, g, 300)
    }

    /** Hands a gesture to the system for [svc] (a seam: a test swaps it for one whose answer never comes). */
    internal var send: (AccessibilityService, GestureDescription, AccessibilityService.GestureResultCallback) -> Boolean =
        { svc, g, cb -> svc.dispatchGesture(g, cb, null) }

    /**
     * Sends [g] and waits for the system's answer, at most [durationMs] + [GESTURE_GRACE_MS]. On the phone (26 Nov) an answer never came
     * and the hand waited, holding what it had recorded, until the run's outer limit stopped it with nothing. A lost answer is null, not
     * false: the gesture may have landed, so the caller looks before doing it again (Codex review).
     */
    private suspend fun gesture(svc: AccessibilityService, g: GestureDescription, durationMs: Long): Boolean? =
        withTimeoutOrNull(durationMs + GESTURE_GRACE_MS) {
            suspendCancellableCoroutine { c ->
                val sent = send(svc, g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
                })
                if (!sent && c.isActive) c.resume(false)
            }
        } ?: null.also { Log.w("MisuraAgent", "gesture: no answer from the system in ${durationMs + GESTURE_GRACE_MS} ms; outcome unknown") }

    internal const val GESTURE_GRACE_MS = 3_000L
}
