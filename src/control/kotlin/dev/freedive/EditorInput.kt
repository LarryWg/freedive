package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod.AccessibilityInputConnection
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import java.security.MessageDigest

// Compare a reviewed query locally, including edits that keep the same length.
internal class SearchField(val node: ControlNode, value: String) {
    private val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())

    override fun equals(other: Any?) =
        other is SearchField && node == other.node && digest.contentEquals(other.digest)

    override fun hashCode() = node.hashCode()
}

private fun Node.setEntry(value: String) = performAction(Node.ACTION_SET_TEXT, Bundle().apply {
    putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
})

private fun AccessibilityService.hasFocus(node: Node): Boolean {
    val active = findFocus(Node.FOCUS_INPUT) ?: return false
    val same = active == node
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT < 33 && active !== node) active.recycle()
    return same
}

@RequiresApi(33)
private class Editor(val info: EditorInfo, val connection: AccessibilityInputConnection)

@RequiresApi(33)
private fun AccessibilityService.inputFor(node: Node, search: Boolean, personal: Boolean = false): Editor? {
    if (!node.isFocused || !node.isEditable || node.isPassword || !node.isVisibleToUser ||
        !node.isEnabled || privateInput(node.inputType, personal)) return null
    val ime = inputMethod ?: return null
    val editor = ime.currentInputEditorInfo ?: return null
    if (!ime.currentInputStarted || editor.packageName != node.packageName?.toString() ||
        privateInput(editor.inputType, personal) || privateControl(editor.hintText?.toString(), personal)) return null
    if (search && (editor.imeOptions and EditorInfo.IME_MASK_ACTION != EditorInfo.IME_ACTION_SEARCH ||
            editor.actionId != 0 || !editor.actionLabel.isNullOrEmpty())) return null
    if (!hasFocus(node) || ime.currentInputEditorInfo !== editor) return null
    return Editor(editor, ime.currentInputConnection ?: return null)
}

@RequiresApi(33)
internal fun AccessibilityService.searchField(node: Node, id: ControlNode): SearchField? {
    if (node.isShowingHintText || inputFor(node, true) == null) return null
    val value = node.text?.toString() ?: return null
    if (!value.isVisibleValue(MAX_ENTRY) || privateControl(value)) return null
    return SearchField(id, value)
}

@RequiresApi(33)
internal fun AccessibilityService.submitSearch(
    node: Node, field: SearchField, running: () -> Boolean, refresh: () -> Unit
): Boolean {
    val editor = inputFor(node, true) ?: return false
    if (!running()) return false
    refresh()
    if (searchField(node, field.node) != field || !running() || inputMethod?.currentInputEditorInfo !== editor.info)
        return false
    editor.connection.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
    return true
}

// Called on the accessibility read worker. Wait only for a focus transition or a missing IME.
internal fun AccessibilityService.enterText(
    node: Node, value: String, allowIme: Boolean, personal: Boolean, running: () -> Boolean, refresh: () -> Boolean
): Boolean {
    if (!running()) return false
    if (!node.isFocused && (node.actionList.none { it.id == Node.ACTION_FOCUS } ||
            !node.performAction(Node.ACTION_FOCUS))) return false
    var hadFocus = node.isFocused
    val deadline = SystemClock.elapsedRealtime() + 650L
    var triedSetText = false
    do {
        if (!running() || !refresh() || hadFocus && !node.isFocused) return false
        hadFocus = node.isFocused
        if (!emptyEditor(node.text, node.hintText, node.isShowingHintText)) {
            return triedSetText && !node.isShowingHintText && node.text?.toString() == value
        }
        if (node.isFocused) {
            if (!triedSetText && node.actionList.any { it.id == Node.ACTION_SET_TEXT }) {
                if (!hasFocus(node) || !running()) return false
                if (node.setEntry(value)) return true
                triedSetText = true
            } else if (allowIme && Build.VERSION.SDK_INT >= 33) {
                val editor = inputFor(node, false, personal)
                if (editor != null) {
                    val around = editor.connection.getSurroundingText(1, 1, 0) ?: return false
                    if (around.text.isNotEmpty() || around.selectionStart != 0 || around.selectionEnd != 0 ||
                        !running() || !refresh() || !emptyEditor(node.text, node.hintText, node.isShowingHintText) ||
                        inputFor(node, false, personal)?.info !== editor.info || !running() ||
                        inputMethod?.currentInputEditorInfo !== editor.info) return false
                    editor.connection.commitText(value, 1, null)
                    return true
                }
            } else return false
        }
        SystemClock.sleep(30)
    } while (SystemClock.elapsedRealtime() < deadline)
    return false
}
