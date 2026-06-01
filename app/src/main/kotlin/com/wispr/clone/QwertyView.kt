package com.wispr.clone

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnection
import android.widget.Button
import android.widget.LinearLayout

/**
 * Lowercase-only QWERTY fallback. No shift state. Bottom row: IME switch, space, enter.
 * Backspace is the rightmost key on the bottom letter row.
 */
class QwertyView(
    context: Context,
    private val inputConn: () -> InputConnection?,
    private val onSwitchIme: () -> Unit,
    private val onAnyKeyPressed: () -> Unit
) : LinearLayout(context) {

    init {
        orientation = VERTICAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        addRow(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"))
        addRow(listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"))
        addBottomLetterRow(listOf("z", "x", "c", "v", "b", "n", "m"))
        addControlRow()
    }

    private fun addRow(letters: List<String>) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(3)
            }
        }
        for (letter in letters) row.addView(makeLetterKey(letter, weight = 1f))
        addView(row)
    }

    private fun addBottomLetterRow(letters: List<String>) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(3)
            }
        }
        // Leading spacer (half-key) for visual offset
        row.addView(spacer(0.5f))
        for (letter in letters) row.addView(makeLetterKey(letter, weight = 1f))
        // Backspace key (wider)
        row.addView(makeControlKey(context.getString(R.string.key_backspace), weight = 1.5f) {
            inputConn()?.deleteSurroundingText(1, 0)
            onAnyKeyPressed()
        })
        addView(row)
    }

    private fun addControlRow() {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply {
                topMargin = dp(6)
            }
        }
        row.addView(makeControlKey(context.getString(R.string.key_switch_ime), weight = 1f) {
            onSwitchIme()
        })
        row.addView(makeControlKey(",", weight = 1f) {
            inputConn()?.commitText(",", 1)
            onAnyKeyPressed()
        })
        row.addView(makeControlKey(context.getString(R.string.key_space), weight = 5f) {
            inputConn()?.commitText(" ", 1)
            onAnyKeyPressed()
        })
        row.addView(makeControlKey(".", weight = 1f) {
            inputConn()?.commitText(".", 1)
            onAnyKeyPressed()
        })
        row.addView(makeControlKey(context.getString(R.string.key_enter), weight = 2f) {
            val conn = inputConn() ?: return@makeControlKey
            conn.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            conn.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            onAnyKeyPressed()
        })
        addView(row)
    }

    private fun makeLetterKey(letter: String, weight: Float): Button =
        Button(context).apply {
            text = letter
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setBackgroundColor(Color.parseColor("#1E2530"))
            setTextColor(Color.parseColor("#E6ECF5"))
            typeface = Typeface.DEFAULT
            stateListAnimator = null
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                marginStart = dp(2); marginEnd = dp(2)
            }
            setOnClickListener {
                inputConn()?.commitText(letter, 1)
                onAnyKeyPressed()
            }
        }

    private fun makeControlKey(label: String, weight: Float, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setBackgroundColor(Color.parseColor("#2A3340"))
            setTextColor(Color.parseColor("#E6ECF5"))
            gravity = Gravity.CENTER
            stateListAnimator = null
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                marginStart = dp(2); marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }

    private fun spacer(weight: Float): View =
        View(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
