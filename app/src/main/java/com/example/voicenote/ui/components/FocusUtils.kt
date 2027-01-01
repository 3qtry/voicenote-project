package com.example.voicenote.ui.components

import android.graphics.Rect as AndroidRect
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.UUID

/**
 * Отслеживает границы всех текстовых полей ввода в текущем окне (Activity или Dialog),
 * чтобы безопасно снимать фокус при нажатии вне любого поля ввода, не мешая переключению
 * между полями, выделению текста и нажатию на trailing-иконки внутри поля.
 */
class FocusedInputTracker {
    private val inputBounds = LinkedHashMap<String, Rect>()
    private val focusedIds = LinkedHashSet<String>()

    val hasFocusedInput: Boolean
        get() = focusedIds.isNotEmpty()

    fun updateBounds(id: String, bounds: Rect) {
        inputBounds[id] = bounds
    }

    fun updateFocused(id: String, focused: Boolean) {
        if (focused) {
            focusedIds.add(id)
        } else {
            focusedIds.remove(id)
        }
    }

    fun unregister(id: String) {
        inputBounds.remove(id)
        focusedIds.remove(id)
    }

    fun containsAnyInput(pointInRoot: Offset): Boolean {
        return inputBounds.values.any { rect -> rect.contains(pointInRoot) }
    }

    fun clearFocused() {
        focusedIds.clear()
    }
}

val LocalFocusedInputTracker = compositionLocalOf<FocusedInputTracker?> { null }

/**
 * Обёртка уровня окна (Activity или Dialog):
 * 1. Снимает фокус со всех полей ввода, как только скрывается экранная клавиатура.
 * 2. Снимает фокус и скрывает клавиатуру при нажатии в любую точку вне полей ввода.
 */
@Composable
fun FocusDismissHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val tracker = remember { FocusedInputTracker() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val density = LocalDensity.current

    val imeState = remember(view) { ImeVisibilityHolder() }
    val imeBottomPx = WindowInsets.ime.getBottom(density)

    fun handleImeVisibilityChange(nowVisible: Boolean) {
        if (imeState.wasVisible && !nowVisible) {
            focusManager.clearFocus(force = true)
            tracker.clearFocused()
        }
        imeState.wasVisible = nowVisible
    }

    LaunchedEffect(imeBottomPx) {
        val nowVisible = imeBottomPx > 0 || isSoftKeyboardVisible(view)
        handleImeVisibilityChange(nowVisible)
    }

    DisposableEffect(view, focusManager) {
        imeState.wasVisible = imeBottomPx > 0 || isSoftKeyboardVisible(view)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            val nowVisible = isSoftKeyboardVisible(view)
            handleImeVisibilityChange(nowVisible)
        }
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose {
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
            }
        }
    }

    val hostOrigin = remember { HostOriginHolder() }

    CompositionLocalProvider(LocalFocusedInputTracker provides tracker) {
        Box(
            modifier = modifier
                .onGloballyPositioned { coords ->
                    hostOrigin.originInRoot = coords.positionInRoot()
                }
                .pointerInput(focusManager, keyboardController, tracker) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial
                        )
                        val downPos = down.position
                        val touchSlop = viewConfiguration.touchSlop
                        var exceededSlop = false
                        var upPos: Offset? = null

                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Final)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if ((change.position - downPos).getDistance() > touchSlop) {
                                exceededSlop = true
                            }
                            if (!change.pressed) {
                                upPos = change.position
                                break
                            }
                        }

                        if (!exceededSlop && upPos != null && tracker.hasFocusedInput) {
                            val tapInRoot = hostOrigin.originInRoot + upPos
                            if (!tracker.containsAnyInput(tapInRoot)) {
                                focusManager.clearFocus(force = true)
                                keyboardController?.hide()
                                tracker.clearFocused()
                            }
                        }
                    }
                },
            content = content
        )
    }
}

/**
 * Регистрирует текстовое поле в ближайшем [FocusDismissHost] для корректного снятия фокуса
 * при нажатии вне поля ввода.
 */
fun Modifier.trackFocusInput(): Modifier = composed {
    val tracker = LocalFocusedInputTracker.current ?: return@composed this
    val fieldId = remember { UUID.randomUUID().toString() }

    DisposableEffect(tracker, fieldId) {
        onDispose {
            tracker.unregister(fieldId)
        }
    }

    this
        .onGloballyPositioned { coords ->
            tracker.updateBounds(fieldId, coords.boundsInRoot())
        }
        .onFocusChanged { state ->
            tracker.updateFocused(fieldId, state.isFocused || state.hasFocus)
        }
}

private class ImeVisibilityHolder(var wasVisible: Boolean = false)
private class HostOriginHolder(var originInRoot: Offset = Offset.Zero)

private fun isSoftKeyboardVisible(view: View): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val insets = ViewCompat.getRootWindowInsets(view)
        if (insets != null) {
            return insets.isVisible(WindowInsetsCompat.Type.ime())
        }
    }
    val visibleFrame = AndroidRect()
    view.getWindowVisibleDisplayFrame(visibleFrame)
    val rootHeight = view.rootView?.height ?: view.height
    if (rootHeight <= 0) return false
    val obscuredHeight = rootHeight - visibleFrame.bottom
    return obscuredHeight > rootHeight * 0.15f
}
