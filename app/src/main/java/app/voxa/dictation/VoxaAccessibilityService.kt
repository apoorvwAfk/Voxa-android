package app.voxa.dictation

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class VoxaAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: VoxaAccessibilityService? = null
            private set

        @Volatile
        var onEditablePresenceChanged: ((Boolean) -> Unit)? = null

        @Volatile
        var lastEditablePresence: Boolean = true
            private set

        private val CODE_MAP = mapOf(
            "ControlLeft" to KeyEvent.KEYCODE_CTRL_LEFT,
            "ControlRight" to KeyEvent.KEYCODE_CTRL_RIGHT,
            "AltLeft" to KeyEvent.KEYCODE_ALT_LEFT,
            "AltRight" to KeyEvent.KEYCODE_ALT_RIGHT,
            "ShiftLeft" to KeyEvent.KEYCODE_SHIFT_LEFT,
            "ShiftRight" to KeyEvent.KEYCODE_SHIFT_RIGHT,
            "MetaLeft" to KeyEvent.KEYCODE_META_LEFT,
            "MetaRight" to KeyEvent.KEYCODE_META_RIGHT,
            "Space" to KeyEvent.KEYCODE_SPACE,
            "CapsLock" to KeyEvent.KEYCODE_CAPS_LOCK,
            "Tab" to KeyEvent.KEYCODE_TAB,
            "Enter" to KeyEvent.KEYCODE_ENTER,
            "NumpadEnter" to KeyEvent.KEYCODE_NUMPAD_ENTER,
            "Backspace" to KeyEvent.KEYCODE_DEL,
            "Delete" to KeyEvent.KEYCODE_FORWARD_DEL,
            "Insert" to KeyEvent.KEYCODE_INSERT,
            "Home" to KeyEvent.KEYCODE_MOVE_HOME,
            "End" to KeyEvent.KEYCODE_MOVE_END,
            "PageUp" to KeyEvent.KEYCODE_PAGE_UP,
            "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN,
            "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
            "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP,
            "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN,
            "ScrollLock" to KeyEvent.KEYCODE_SCROLL_LOCK,
            "Pause" to KeyEvent.KEYCODE_BREAK,
            "NumLock" to KeyEvent.KEYCODE_NUM_LOCK,
            "ContextMenu" to KeyEvent.KEYCODE_MENU,
            "BracketLeft" to KeyEvent.KEYCODE_LEFT_BRACKET,
            "BracketRight" to KeyEvent.KEYCODE_RIGHT_BRACKET,
            "Semicolon" to KeyEvent.KEYCODE_SEMICOLON,
            "Quote" to KeyEvent.KEYCODE_APOSTROPHE,
            "Comma" to KeyEvent.KEYCODE_COMMA,
            "Period" to KeyEvent.KEYCODE_PERIOD,
            "Slash" to KeyEvent.KEYCODE_SLASH,
            "Backslash" to KeyEvent.KEYCODE_BACKSLASH,
            "Minus" to KeyEvent.KEYCODE_MINUS,
            "Equal" to KeyEvent.KEYCODE_EQUALS,
            "Backquote" to KeyEvent.KEYCODE_GRAVE,
            "NumpadMultiply" to KeyEvent.KEYCODE_NUMPAD_MULTIPLY,
            "NumpadAdd" to KeyEvent.KEYCODE_NUMPAD_ADD,
            "NumpadSubtract" to KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
            "NumpadDecimal" to KeyEvent.KEYCODE_NUMPAD_DOT,
            "NumpadDivide" to KeyEvent.KEYCODE_NUMPAD_DIVIDE,
            "F1" to KeyEvent.KEYCODE_F1,
            "F2" to KeyEvent.KEYCODE_F2,
            "F3" to KeyEvent.KEYCODE_F3,
            "F4" to KeyEvent.KEYCODE_F4,
            "F5" to KeyEvent.KEYCODE_F5,
            "F6" to KeyEvent.KEYCODE_F6,
            "F7" to KeyEvent.KEYCODE_F7,
            "F8" to KeyEvent.KEYCODE_F8,
            "F9" to KeyEvent.KEYCODE_F9,
            "F10" to KeyEvent.KEYCODE_F10,
            "F11" to KeyEvent.KEYCODE_F11,
            "F12" to KeyEvent.KEYCODE_F12
        )

        fun domCodeToAndroidKeyCode(code: String): Int {
            CODE_MAP[code]?.let { return it }
            if (code.startsWith("Key") && code.length == 4) {
                val ch = code[3]
                if (ch in 'A'..'Z') return KeyEvent.KEYCODE_A + (ch - 'A')
            }
            if (code.startsWith("Digit") && code.length == 6) {
                val ch = code[5]
                if (ch in '0'..'9') return KeyEvent.KEYCODE_0 + (ch - '0')
            }
            if (code.startsWith("Numpad") && code.length == 7) {
                val ch = code[6]
                if (ch in '0'..'9') return KeyEvent.KEYCODE_NUMPAD_0 + (ch - '0')
            }
            return 0
        }

        private fun isModifierKeyCode(kc: Int): Boolean =
            kc == KeyEvent.KEYCODE_CTRL_LEFT || kc == KeyEvent.KEYCODE_CTRL_RIGHT ||
                kc == KeyEvent.KEYCODE_ALT_LEFT || kc == KeyEvent.KEYCODE_ALT_RIGHT ||
                kc == KeyEvent.KEYCODE_SHIFT_LEFT || kc == KeyEvent.KEYCODE_SHIFT_RIGHT ||
                kc == KeyEvent.KEYCODE_META_LEFT || kc == KeyEvent.KEYCODE_META_RIGHT
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val downKeys = mutableSetOf<Int>()
    private val swallowedKeys = mutableSetOf<Int>()
    private var activeCombo = false
    private var lastKeyEventMs = 0L

    @Volatile
    private var targetKeyCodes: Set<Int> = setOf(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_V)

    @Volatile
    private var volumeHoldEnabled: Boolean = false
    private var volDownPressed = false
    private var volHoldTriggered = false
    private val volHoldRunnable = Runnable {
        if (volDownPressed && volumeHoldEnabled && !volHoldTriggered) {
            volHoldTriggered = true
            VoxaEngine.onTriggerDown(this@VoxaAccessibilityService)
        }
    }

    private val stuckKeyGuard = object : Runnable {
        override fun run() {
            if (activeCombo && (SystemClock.uptimeMillis() - lastKeyEventMs) > 3500L) {
                // Only reset if user is not in hands-free mode; prevents missed KEY_UP locks
                if (!VoxaEngine.isHandsFreeLocked()) {
                    downKeys.clear()
                    swallowedKeys.clear()
                    activeCombo = false
                    VoxaEngine.onTriggerUp(this@VoxaAccessibilityService)
                }
            }
            if (activeCombo) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        VoxaEngine.init(this)
        refreshHotkeys()
        mainHandler.postDelayed(editableCheckRunnable, 200L)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stuckKeyGuard)
        mainHandler.removeCallbacks(volHoldRunnable)
        mainHandler.removeCallbacks(editableCheckRunnable)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private val editableCheckRunnable = Runnable {
        val cb = onEditablePresenceChanged ?: return@Runnable
        val hasEditable = computeHasVisibleEditableOnScreen()
        if (hasEditable != lastEditablePresence) {
            lastEditablePresence = hasEditable
            cb(hasEditable)
        }
    }

    private fun isNodeEditableLike(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        if (node.isEditable) return true
        if (node.inputType != 0) return true
        val cls = node.className?.toString()
        if (cls != null && cls.contains("EditText", ignoreCase = true)) return true
        for (act in node.actionList) {
            if (act.id == AccessibilityNodeInfo.ACTION_SET_TEXT || act.id == AccessibilityNodeInfo.ACTION_PASTE) {
                return true
            }
        }
        return false
    }

    fun checkHasVisibleEditableOnScreen(): Boolean {
        val result = computeHasVisibleEditableOnScreen()
        lastEditablePresence = result
        return result
    }

    private fun computeHasVisibleEditableOnScreen(): Boolean {
        try {
            // 1. Fast path: focused input node (including web contenteditable / role=textbox)
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null) {
                val ok = isNodeEditableLike(focused)
                try { focused.recycle() } catch (_: Exception) {}
                if (ok) return true
            }

            // 2. Fast path: if soft keyboard (IME) is visible, user is ready to type
            val winList = windows
            if (winList != null) {
                for (w in winList) {
                    if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        return true
                    }
                }
            }

            // 3. Fast path: previously focused editable field still visible on screen
            val cached = lastEditableNode
            if (cached != null) {
                val ok = try { cached.refresh() && cached.isVisibleToUser } catch (_: Exception) { false }
                if (ok) return true
            }

            // 4. Bounded scan of active application window(s) for any visible editable field
            val root = rootInActiveWindow
            if (root != null) {
                val found = hasVisibleEditableInTree(root, intArrayOf(0))
                try { root.recycle() } catch (_: Exception) {}
                if (found) return true
            }
            if (winList != null) {
                for (w in winList) {
                    if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = w.root ?: continue
                    val found = hasVisibleEditableInTree(r, intArrayOf(0))
                    try { r.recycle() } catch (_: Exception) {}
                    if (found) return true
                }
            }
        } catch (_: Exception) {
        }
        return false
    }

    private fun hasVisibleEditableInTree(node: AccessibilityNodeInfo, visited: IntArray): Boolean {
        if (visited[0] >= 900) return false
        visited[0]++
        if (isNodeEditableLike(node)) return true
        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] >= 900) return false
            val child = node.getChild(i) ?: continue
            val found = hasVisibleEditableInTree(child, visited)
            try { child.recycle() } catch (_: Exception) {}
            if (found) return true
        }
        return false
    }

    private var lastEditableNode: AccessibilityNodeInfo? = null

    private fun updateLastEditableNode(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (node.packageName?.toString() == packageName) return
        if (node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }) {
            lastEditableNode?.let { try { it.recycle() } catch (_: Exception) {} }
            lastEditableNode = AccessibilityNodeInfo.obtain(node)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        if (onEditablePresenceChanged != null && (
                ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                ev.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
                ev.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
                ev.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            )
        ) {
            mainHandler.removeCallbacks(editableCheckRunnable)
            mainHandler.postDelayed(editableCheckRunnable, 160L)
        }
        if (ev.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            ev.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        ) {
            val src = ev.source ?: return
            try {
                updateLastEditableNode(src)
            } finally {
                try { src.recycle() } catch (_: Exception) {}
            }
        }
    }

    private fun findEditableInTree(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 18) return null
        if (node.isFocused && (node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE })) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableInTree(child, depth + 1)
            try { child.recycle() } catch (_: Exception) {}
            if (found != null) return found
        }
        return null
    }

    private fun findBestEditableFocus(): AccessibilityNodeInfo? {
        // 1. Direct FOCUS_INPUT (skipping Voxa's own overlay)
        val direct = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (direct != null) {
            if (direct.packageName?.toString() != packageName &&
                (direct.isEditable || direct.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE })
            ) {
                return direct
            }
            try { direct.recycle() } catch (_: Exception) {}
        }

        // 2. Scan all interactive windows (critical on tablets / split-screen / while overlay is visible)
        val winList = try { windows } catch (_: Exception) { null }
        if (winList != null) {
            for (w in winList) {
                val root = try { w.root } catch (_: Exception) { null } ?: continue
                try {
                    if (root.packageName?.toString() == packageName) continue
                    val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (f != null) {
                        if (f.isEditable || f.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }) {
                            return f
                        }
                        try { f.recycle() } catch (_: Exception) {}
                    }
                    val walked = findEditableInTree(root)
                    if (walked != null) return walked
                } finally {
                    try { root.recycle() } catch (_: Exception) {}
                }
            }
        }

        // 3. Fallback to last observed editable node (if still attached)
        val cached = lastEditableNode
        if (cached != null && try { cached.refresh() } catch (_: Exception) { false }) {
            return AccessibilityNodeInfo.obtain(cached)
        }
        return null
    }

    override fun onInterrupt() {}

    fun refreshHotkeys() {
        val cfg = VoxaStore.load(this).cfg
        volumeHoldEnabled = cfg.volumeHoldTrigger
        val mapped = cfg.holdKeys.map { domCodeToAndroidKeyCode(it) }.filter { it != 0 }.toSet()
        if (mapped.isNotEmpty()) {
            targetKeyCodes = mapped
        }
        downKeys.clear()
        swallowedKeys.clear()
        activeCombo = false
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode

        // Escape cancels active recording globally
        if (kc == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_DOWN && VoxaEngine.phase == "rec") {
            downKeys.clear()
            swallowedKeys.clear()
            activeCombo = false
            mainHandler.removeCallbacks(stuckKeyGuard)
            VoxaEngine.cancelDictation()
            return true
        }

        // Optional Volume-Down hold trigger (>400ms) for phone users without hardware keyboards
        if (volumeHoldEnabled && kc == KeyEvent.KEYCODE_VOLUME_DOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        volDownPressed = true
                        volHoldTriggered = false
                        mainHandler.removeCallbacks(volHoldRunnable)
                        mainHandler.postDelayed(volHoldRunnable, 400L)
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(volHoldRunnable)
                    val wasTriggered = volHoldTriggered
                    volDownPressed = false
                    volHoldTriggered = false
                    if (wasTriggered) {
                        VoxaEngine.onTriggerUp(this)
                    } else {
                        // Short tap still lowers volume normally
                        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        am.adjustSuggestedStreamVolume(
                            android.media.AudioManager.ADJUST_LOWER,
                            android.media.AudioManager.USE_DEFAULT_STREAM_TYPE,
                            android.media.AudioManager.FLAG_SHOW_UI
                        )
                    }
                    return true
                }
            }
        }

        val targets = targetKeyCodes
        if (targets.isEmpty() || !targets.contains(kc)) return false

        var swallow = false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                lastKeyEventMs = SystemClock.uptimeMillis()
                if (event.repeatCount > 0) return swallowedKeys.contains(kc)
                downKeys.add(kc)
                if (!isModifierKeyCode(kc)) {
                    val othersDown = targets.all { it == kc || downKeys.contains(it) }
                    if (othersDown) {
                        swallowedKeys.add(kc)
                        swallow = true
                    }
                }
            }
            KeyEvent.ACTION_UP -> {
                lastKeyEventMs = SystemClock.uptimeMillis()
                downKeys.remove(kc)
                if (swallowedKeys.remove(kc)) swallow = true
            }
            else -> return false
        }

        val nowActive = targets.all { downKeys.contains(it) }
        if (nowActive && !activeCombo) {
            activeCombo = true
            mainHandler.removeCallbacks(stuckKeyGuard)
            mainHandler.postDelayed(stuckKeyGuard, 3500L)
            VoxaEngine.onTriggerDown(this)
        } else if (!nowActive && activeCombo) {
            activeCombo = false
            mainHandler.removeCallbacks(stuckKeyGuard)
            VoxaEngine.onTriggerUp(this)
        }
        return swallow
    }

    fun getSelectedText(): String {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return ""
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText) return ""
            val text = focused.text?.toString() ?: return ""
            val start = focused.textSelectionStart
            val end = focused.textSelectionEnd
            if (start >= 0 && end > start && end <= text.length) {
                text.substring(start, end)
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        } finally {
            focused.recycle()
        }
    }

    fun pasteTextAtCursor(text: String, pressEnter: Boolean): Boolean {
        var result = false
        val latch = java.util.concurrent.CountDownLatch(1)
        mainHandler.post {
            try {
                // 1. Populate clipboard first
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Voxa", text))
            } catch (_: Exception) {
            }
            // 2. Give Android's clipboard IPC & target window 80ms to settle before pasting
            mainHandler.postDelayed({
                try {
                    val focused = findBestEditableFocus()
                    if (focused != null) {
                        try {
                            try { focused.refresh() } catch (_: Exception) {}
                            result = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                            if (!result && focused.isEditable) {
                                val isHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    focused.isShowingHintText ||
                                        (!focused.hintText.isNullOrEmpty() && focused.text?.toString() == focused.hintText?.toString())
                                } else {
                                    false
                                }
                                val existing = if (isHint) "" else focused.text?.toString().orEmpty()
                                val selStart = focused.textSelectionStart
                                val selEnd = focused.textSelectionEnd
                                val start = if (selStart >= 0) selStart.coerceIn(0, existing.length) else existing.length
                                val end = if (selEnd >= start) selEnd.coerceIn(start, existing.length) else start
                                val merged = existing.substring(0, start) + text + existing.substring(end)
                                val args = Bundle().apply {
                                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
                                }
                                result = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                                if (result) {
                                    val newPos = (start + text.length).coerceIn(0, merged.length)
                                    val selArgs = Bundle().apply {
                                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newPos)
                                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newPos)
                                    }
                                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                                }
                            }
                            if (result && pressEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                        } finally {
                            try { focused.recycle() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {
                    result = false
                } finally {
                    latch.countDown()
                }
            }, 80L)
        }
        try {
            latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        return result
    }
}
