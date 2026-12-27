package com.example.dpadplayer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.example.dpadplayer.dpad.DpadKeys
import com.example.dpadplayer.dpad.OkHoldTracker
import com.google.android.material.button.MaterialButton

/**
 * Applies a D-pad-friendly focus background to a list item view.
 *
 * Layers (bottom → top):
 *   1. Focused state: high-contrast outline with a very light tint
 *   2. Activated state: subtle now-playing tint
 *   3. RippleDrawable for touch feedback
 *
 * Call this once per ViewHolder in its `init` block.
 */
fun applyItemFocusBackground(view: View) {
    val primary = resolveColor(view.context, com.google.android.material.R.attr.colorPrimary)
    val onSurface = resolveColor(view.context, com.google.android.material.R.attr.colorOnSurface)

    // Shomer look: rows sit on rounded cards and focus gets a blue fill; the other accents have no card.
    val card = themeColorOrNull(view.context, R.attr.shomerCard)
    // Keep fill light so overlay-based focus targets do not hide underlying titles.
    val focusFill = themeColorOrNull(view.context, R.attr.shomerFocusFill)
        ?: Color.argb(0x16, Color.red(primary), Color.green(primary), Color.blue(primary))
    val activeFill = Color.argb(0x12, Color.red(primary), Color.green(primary), Color.blue(primary))
    val focusOuterStroke = themeColorOrNull(view.context, R.attr.shomerFocusOuter)
        ?: Color.argb(0xD9, Color.red(onSurface), Color.green(onSurface), Color.blue(onSurface))
    val focusInnerStroke = Color.argb(0xFF, Color.red(primary), Color.green(primary), Color.blue(primary))
    val activeStroke = Color.argb(0xB3, Color.red(primary), Color.green(primary), Color.blue(primary))

    val focusOuter = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 10f)
        setColor(Color.TRANSPARENT)
        setStroke(dp(view.context, 2f).toInt(), focusOuterStroke)
    }

    val focusInner = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 8f)
        setColor(focusFill)
        setStroke(dp(view.context, 2f).toInt(), focusInnerStroke)
    }

    val focusDrawable = LayerDrawable(arrayOf(focusOuter, focusInner)).apply {
        val inset = dp(view.context, 2f).toInt()
        setLayerInset(1, inset, inset, inset, inset)
    }

    val activeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 8f)
        setColor(activeFill)
        setStroke(dp(view.context, 1.5f).toInt(), activeStroke)
    }

    val stateDrawable = StateListDrawable().apply {
        // focused + playing: focus remains dominant over the now-playing state
        addState(intArrayOf(android.R.attr.state_selected, android.R.attr.state_activated), focusDrawable)
        addState(intArrayOf(android.R.attr.state_selected), focusDrawable)
        // A row that was drawn anew while it had the focus is not marked selected.
        addState(intArrayOf(android.R.attr.state_focused), focusDrawable)
        addState(intArrayOf(android.R.attr.state_activated), activeDrawable)
        addState(intArrayOf(), if (card != null) android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(view.context, 10f)
            setColor(card)
        }, 0, dp(view.context, 2f).toInt(), 0, dp(view.context, 2f).toInt()) else ColorDrawable(Color.TRANSPARENT))
    }

    val ripple = RippleDrawable(
        itemRipple(view.context),
        stateDrawable,
        null
    )
    view.background = ripple
}

fun applyMiniPlayerFocusBackground(view: View) {
    if (view is MaterialButton) return

    val primary = resolveColor(view.context, com.google.android.material.R.attr.colorPrimary)
    val onSurface = resolveColor(view.context, com.google.android.material.R.attr.colorOnSurface)

    val focusFill = themeColorOrNull(view.context, R.attr.shomerFocusFill)
        ?: Color.argb(0x1E, Color.red(primary), Color.green(primary), Color.blue(primary))
    val activeFill = Color.argb(0x10, Color.red(primary), Color.green(primary), Color.blue(primary))
    val focusOuterStroke = Color.argb(0xFF, Color.red(onSurface), Color.green(onSurface), Color.blue(onSurface))
    val focusInnerStroke = Color.argb(0xFF, Color.red(primary), Color.green(primary), Color.blue(primary))
    val activeStroke = Color.argb(0xCC, Color.red(primary), Color.green(primary), Color.blue(primary))

    val focusOuter = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 14f)
        setColor(Color.TRANSPARENT)
        setStroke(dp(view.context, 3f).toInt(), focusOuterStroke)
    }

    val focusInner = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 11f)
        setColor(focusFill)
        setStroke(dp(view.context, 2f).toInt(), focusInnerStroke)
    }

    val focusDrawable = LayerDrawable(arrayOf(focusOuter, focusInner)).apply {
        val inset = dp(view.context, 3f).toInt()
        setLayerInset(1, inset, inset, inset, inset)
    }

    val activeDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 11f)
        setColor(activeFill)
        setStroke(dp(view.context, 2f).toInt(), activeStroke)
    }

    val stateDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_selected, android.R.attr.state_activated), focusDrawable)
        addState(intArrayOf(android.R.attr.state_selected), focusDrawable)
        addState(intArrayOf(android.R.attr.state_activated), activeDrawable)
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }

    view.background = RippleDrawable(
        itemRipple(view.context),
        stateDrawable,
        null
    )
}

fun applyPlayerControlFocusBackground(view: View) {
    if (view is MaterialButton) return
    applyMiniPlayerFocusBackground(view)
}

fun applyTopBarTabFocusBackground(view: View) {
    val primary = resolveColor(view.context, com.google.android.material.R.attr.colorPrimary)

    val selectedFill = Color.argb(0x14, Color.red(primary), Color.green(primary), Color.blue(primary))
    val focusFill = themeColorOrNull(view.context, R.attr.shomerFocusFill)
        ?: Color.argb(0x24, Color.red(primary), Color.green(primary), Color.blue(primary))
    val focusOuterStroke = Color.argb(0xF2, Color.red(primary), Color.green(primary), Color.blue(primary))
    val focusInnerStroke = Color.argb(0x99, Color.red(primary), Color.green(primary), Color.blue(primary))

    val selectedDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 12f)
        setColor(selectedFill)
    }

    val focusOuter = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 12f)
        setColor(Color.TRANSPARENT)
        setStroke(dp(view.context, 2f).toInt(), focusOuterStroke)
    }

    val focusInner = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(view.context, 10f)
        setColor(focusFill)
        setStroke(dp(view.context, 1.5f).toInt(), focusInnerStroke)
    }

    val focusDrawable = LayerDrawable(arrayOf(focusOuter, focusInner)).apply {
        val inset = dp(view.context, 2f).toInt()
        setLayerInset(1, inset, inset, inset, inset)
    }

    val stateDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected), focusDrawable)
        addState(intArrayOf(android.R.attr.state_focused), focusDrawable)
        addState(intArrayOf(android.R.attr.state_selected), selectedDrawable)
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }

    view.background = RippleDrawable(
        if (themeColorOrNull(view.context, R.attr.shomerFocusFill) != null) itemRipple(view.context)
        else ColorStateList.valueOf(Color.argb(0x33, Color.red(primary), Color.green(primary), Color.blue(primary))),
        stateDrawable,
        null
    )
}

fun materialButtonFocusChangeHandler(button: MaterialButton): (View, Boolean) -> Unit {
    val context = button.context
    val primary = resolveColor(context, com.google.android.material.R.attr.colorPrimary)
    val onSurface = resolveColor(context, com.google.android.material.R.attr.colorOnSurface)
    val defaultBackgroundTint = button.backgroundTintList
    val defaultStrokeColor = button.strokeColor
    val defaultStrokeWidth = button.strokeWidth
    val defaultScaleX = button.scaleX
    val defaultScaleY = button.scaleY
    val shomerFill = themeColorOrNull(context, R.attr.shomerFocusFill)
    val focusFill = ColorStateList.valueOf(
        shomerFill ?: Color.argb(0x36, Color.red(primary), Color.green(primary), Color.blue(primary))
    )
    // The color of the working button: the list's default is the one for a disabled button.
    val defaultTintAlpha = Color.alpha(
        defaultBackgroundTint?.getColorForState(intArrayOf(android.R.attr.state_enabled), Color.TRANSPARENT)
            ?: Color.TRANSPARENT
    )
    // Shomer: an accent ring, except on a button that is itself filled with the accent.
    val accentRing = shomerFill != null && defaultTintAlpha <= 0x20
    val focusStroke = ColorStateList.valueOf(if (accentRing) primary else onSurface)
    val focusStrokeWidth = maxOf(defaultStrokeWidth, dp(context, if (accentRing) 2f else 3f).toInt())

    // Its words and icon take the focus color, as on a row.
    val focusText = if (accentRing) themeColorOrNull(context, R.attr.rowFocusText) else null
    val defaultTextColors = button.textColors
    val defaultIconTint = button.iconTint
    if (shomerFill != null && !accentRing) {
        // The usual ripple makes a focused filled button so pale that its white icon is hard to see.
        val pressed = button.rippleColor?.getColorForState(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed), Color.TRANSPARENT
        ) ?: Color.TRANSPARENT
        button.rippleColor = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(pressed, Color.TRANSPARENT)
        )
    }

    if (accentRing) button.rippleColor = itemRipple(context)

    return { _, hasFocus ->
        if (focusText != null) {
            button.setTextColor(if (hasFocus) ColorStateList.valueOf(focusText) else defaultTextColors)
            button.iconTint = if (hasFocus) ColorStateList.valueOf(focusText) else defaultIconTint
        }
        if (hasFocus) {
            if (defaultTintAlpha <= 0x20) {
                button.backgroundTintList = focusFill
            }
            button.strokeColor = focusStroke
            button.strokeWidth = focusStrokeWidth
            button.scaleX = 1.08f
            button.scaleY = 1.08f
            button.translationZ = dp(context, 2f)
        } else {
            button.backgroundTintList = defaultBackgroundTint
            button.strokeColor = defaultStrokeColor
            button.strokeWidth = defaultStrokeWidth
            button.scaleX = defaultScaleX
            button.scaleY = defaultScaleY
            button.translationZ = 0f
        }
        button.invalidate()
    }
}

/** The ripple of a focusable item. In the Shomer look it leaves the focus fill's own color as it is. */
private fun itemRipple(context: Context): ColorStateList =
    if (themeColorOrNull(context, R.attr.shomerFocusFill) != null) {
        AppCompatResources.getColorStateList(context, R.color.shomer_item_ripple)
    } else {
        ColorStateList.valueOf(resolveColor(context, android.R.attr.colorControlHighlight))
    }

private fun dp(context: Context, value: Float): Float =
    value * context.resources.displayMetrics.density

/** The color of a theme attribute, or null in a theme that does not set it. */
fun themeColorOrNull(context: Context, attrRes: Int): Int? {
    val tv = TypedValue()
    if (!context.theme.resolveAttribute(attrRes, tv, true)) return null
    return if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) tv.data else null
}

/** Rows whose focus lands on a layer beside their words: the words take the focus color with it. */
fun markRowTexts(focusLayer: View, focused: Boolean) {
    if (focusLayer.id != R.id.clickable_item) return
    val row = focusLayer.parent as? ViewGroup ?: return
    for (i in 0 until row.childCount) {
        val child = row.getChildAt(i)
        if (child is ViewGroup && child !== focusLayer || child is TextView && child !is android.widget.Button) {
            child.isSelected = focused
        }
    }
}

/**
 * Resolves a theme color attribute to an ARGB int.
 */
fun resolveColor(context: Context, attrRes: Int): Int {
    val tv = TypedValue()
    context.theme.resolveAttribute(attrRes, tv, true)
    return if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
        tv.data
    } else {
        context.getColor(tv.resourceId)
    }
}

/**
 * Sets up standard D-pad behaviour on a RecyclerView item view:
 *  - onFocusChangeListener: sets isSelected = hasFocus (drives focus highlight)
 *  - onKeyListener: OK (centre / Enter / numpad Enter) fires onClick on key-up;
 *    holding OK calls [onHold] once, or performLongClick() when none is given
 */
fun View.setupDpadItem(
    onFocusChanged: ((View, Boolean) -> Unit)? = null,
    onHold: (() -> Boolean)? = null,
    onClick: () -> Unit
) {
    val okTracker = OkHoldTracker()
    setOnFocusChangeListener { v, hasFocus ->
        if (!hasFocus) okTracker.reset()
        v.isSelected = hasFocus
        markRowTexts(v, hasFocus)
        onFocusChanged?.invoke(v, hasFocus)
    }
    // OK acts on key-up; holding OK runs the view's long-click (row menu) once.
    setOnKeyListener { v, keyCode, event ->
        if (DpadKeys.isOk(keyCode)) {
            okTracker.onOkKey(event, onClick = onClick, onHold = onHold ?: { v.performLongClick() })
        } else false
    }
}

/**
 * Gives a list row's transparent focus overlay a spoken label.
 *
 * Rows are built as a focusable/clickable overlay on top of sibling TextViews
 * (the transparent-overlay style used throughout this app). That keeps D-pad focus to a
 * single stop per row, but it also means the overlay has no text of its own —
 * so a screen reader announces an unlabeled button. Pointing the overlay's
 * contentDescription at the row's own text keeps one focus stop *and* gives it
 * a name.
 */
fun View.announceAs(label: CharSequence) {
    contentDescription = label
}

/**
 * Describes a row as a button, optionally including its secondary detail line
 * (e.g. "Abbey Road, 17 songs").
 */
fun View.announceRow(primary: CharSequence, secondary: CharSequence? = null) {
    contentDescription = if (secondary.isNullOrBlank()) "$primary" else "$primary, $secondary"
}
