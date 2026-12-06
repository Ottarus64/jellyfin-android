package org.jellyfin.mobile.player.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.jellyfin.mobile.R
import org.jellyfin.mobile.romeserver.RomeserverTheme
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Romeserver: Auswahl im Player (Tonspur, Untertitel, Geschwindigkeit, Qualität, Wiedergabe) als ruhige dunkle Karte
 * statt des grauen System-Menüs. Überschrift, große Zeilen mit Sprache und darunter den Einzelheiten
 * („Dolby Digital · 5.1 · Standard“), Häkchen in der Akzentfarbe, sanft gerundete Auswahl. Öffnet schnell über dem Knopf.
 */
class RsPlayerMenu(
    private val anchor: View,
    private val title: String,
    private val onDismissed: () -> Unit,
    /** true: Zeile gilt als gewählt (Häkchen) */
    private val onSelected: (Item) -> Boolean,
) {
    data class Item(val id: Int, val title: String, val detail: String? = null)

    var items: List<Item> = emptyList()
    var checkedId: Int? = null
    private var popup: PopupWindow? = null
    private var card: View? = null

    val isShowing: Boolean get() = popup?.isShowing == true

    @Suppress("LongMethod", "MagicNumber")
    fun show() {
        if (isShowing || items.isEmpty()) return
        val ctx = anchor.context
        val dm = ctx.resources.displayMetrics
        fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, dm).roundToInt()
        val accent = RomeserverTheme.playerAccent()
        val root = anchor.rootView
        val screenW = root.width.takeIf { it > 0 } ?: dm.widthPixels
        val screenH = root.height.takeIf { it > 0 } ?: dm.heightPixels
        val width = min(dp(300f), screenW - dp(24f))

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(CARD)
                setStroke(dp(1f), STROKE)
            }
            setPadding(0, dp(4f), 0, dp(6f))
        }
        val header = TextView(ctx).apply {
            text = title
            setTextColor(TEXT_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f
            setPadding(dp(18f), dp(8f), dp(18f), dp(4f))
        }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var checkedRow: View? = null
        items.forEach { item ->
            val selected = item.id == checkedId
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44f)
                setPadding(dp(12f), dp(6f), dp(10f), dp(6f))
                val shape = { color: Int -> GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(color) } }
                background = RippleDrawable(ColorStateList.valueOf(RIPPLE), if (selected) shape(SELECTED) else null, shape(Color.WHITE))
                isClickable = true
                isFocusable = true
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(
                TextView(ctx).apply {
                    text = item.title
                    setTextColor(TEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                    maxLines = 2
                },
            )
            if (!item.detail.isNullOrBlank()) {
                texts.addView(
                    TextView(ctx).apply {
                        text = item.detail
                        setTextColor(TEXT_FAINT)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(1f), 0, 0)
                    },
                )
            }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(
                ImageView(ctx).apply {
                    setImageResource(R.drawable.rs_ic_check)
                    imageTintList = ColorStateList.valueOf(accent)
                    visibility = if (selected) View.VISIBLE else View.INVISIBLE
                },
                LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { marginStart = dp(10f) },
            )
            row.contentDescription = listOfNotNull(item.title, item.detail).joinToString(", ")
            row.setOnClickListener {
                if (onSelected(item)) checkedId = item.id
                dismiss()
            }
            if (selected) checkedRow = row
            list.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(5f)
                    marginEnd = dp(5f)
                },
            )
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
        box.addView(header)
        box.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Lage: Unterkante knapp über der Zeitleiste (die bleibt frei), Oberkante nie über der Titelleiste; waagrecht am Knopf
        // ausgerichtet (am Rand gehalten). Höhe so groß wie nötig – passt es nicht, wird geblättert.
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val margin = dp(12f)
        val seek = root.findViewById<View>(R.id.seek_bar_container)?.takeIf { it.isShown && it.height > 0 }
        val bar = root.findViewById<View>(R.id.toolbar)?.takeIf { it.isShown && it.height > 0 }
        val pos = IntArray(2)
        val bottomLimit = seek?.let { it.getLocationInWindow(pos); pos[1] - dp(6f) } ?: (loc[1] - dp(10f))
        val topLimit = bar?.let { it.getLocationInWindow(pos); pos[1] + it.height + dp(2f) } ?: margin
        val maxH = min((screenH * MAX_HEIGHT_FRACTION).toInt(), (bottomLimit - topLimit).coerceAtLeast(dp(140f)))
        box.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        var height = box.measuredHeight
        if (height > maxH) {
            scroll.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH - (height - scroll.measuredHeight))
            height = maxH
        }
        val x = (loc[0] + anchor.width / 2 - width / 2).coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        var y = bottomLimit - height
        if (y < margin) y = (loc[1] + anchor.height + dp(10f)).coerceAtMost((screenH - height - margin).coerceAtLeast(margin))

        val pw = PopupWindow(box, width, height, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            animationStyle = 0
            setOnDismissListener {
                popup = null
                card = null
                onDismissed()
            }
        }
        pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        popup = pw
        card = box

        // Auftritt: kurz und vom Knopf her
        box.pivotX = (loc[0] + anchor.width / 2 - x).toFloat().coerceIn(0f, width.toFloat())
        box.pivotY = if (y < loc[1]) height.toFloat() else 0f
        box.alpha = 0f
        box.scaleX = ENTER_SCALE
        box.scaleY = ENTER_SCALE
        box.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ENTER_MS).setInterpolator(DecelerateInterpolator(2f)).start()
        checkedRow?.let { row -> scroll.post { scroll.scrollTo(0, (row.top - dp(44f)).coerceAtLeast(0)) } }
    }

    fun dismiss() {
        val pw = popup ?: return
        val box = card
        if (box == null) {
            pw.dismiss()
            return
        }
        box.animate().cancel()
        box.animate().alpha(0f).setDuration(EXIT_MS).withEndAction { if (pw.isShowing) pw.dismiss() }.start()
    }

    private companion object {
        const val CARD = 0xF5202126.toInt()
        const val STROKE = 0x17FFFFFF
        const val SELECTED = 0x12FFFFFF
        const val RIPPLE = 0x24FFFFFF
        const val TEXT = 0xFFEDEDF0.toInt()
        const val TEXT_DIM = 0x99EDEDF0.toInt()
        const val TEXT_FAINT = 0x8CEDEDF0.toInt()
        const val MAX_HEIGHT_FRACTION = 0.58f
        const val ENTER_SCALE = 0.96f
        const val ENTER_MS = 150L
        const val EXIT_MS = 110L
    }
}
