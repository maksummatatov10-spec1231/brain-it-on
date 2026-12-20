package com.arena.inkbrain.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arena.inkbrain.model.Level
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The level list is a real RecyclerView (AndroidX) instead of a hand written scroller:
 * it brings proper fling physics, edge glow, item animations and accessibility.
 * Rows are grouped by pack with a full width section header.
 */
class LevelsPanel(context: Context) : FrameLayout(context) {

    fun interface Listener {
        fun onLevelPicked(levelId: Int)
    }

    var listener: Listener? = null

    private val d = resources.displayMetrics.density
    val list = RecyclerView(context)
    private val adapter = LevelsAdapter { id -> listener?.onLevelPicked(id) }

    private var pending: List<Level> = emptyList()
    private var starsOf: (Int) -> Int = { 0 }
    private var unlockedOf: (Level) -> Boolean = { true }

    init {
        list.layoutManager = GridLayoutManager(context, 3).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.items.getOrNull(position) is Row.Header) 3 else 1
            }
        }
        list.adapter = adapter
        list.clipToPadding = false
        list.overScrollMode = View.OVER_SCROLL_ALWAYS
        list.setHasFixedSize(false)
        list.itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator()
        list.setPadding(0, (10 * d).toInt(), 0, (18 * d).toInt())
        list.addItemDecoration(Spacing((5 * d).toInt()))
        addView(
            list,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
    }

    fun bind(levels: List<Level>, stars: (Int) -> Int, unlocked: (Level) -> Boolean) {
        pending = levels
        starsOf = stars
        unlockedOf = unlocked
        rebuild()
    }

    /** Re-reads stars / unlock state, e.g. after finishing a level. */
    fun refresh() = rebuild()

    private fun rebuild() {
        val rows = ArrayList<Row>(pending.size + 4)
        var lastPack = -1
        for (level in pending) {
            if (level.pack != lastPack) {
                lastPack = level.pack
                val key = when (level.pack) {
                    1 -> "pack_basics"
                    2 -> "pack_materials"
                    else -> "pack_mechanics"
                }
                rows.add(Row.Header(key, context.getString(resId(key))))
            }
            rows.add(Row.Tile(level, starsOf(level.id), unlockedOf(level)))
        }
        adapter.submit(rows)
    }

    private fun resId(key: String): Int {
        val id = resources.getIdentifier(key, "string", context.packageName)
        return if (id != 0) id else android.R.string.ok
    }

    fun scrollToTop() = list.scrollToPosition(0)

    private class Spacing(private val half: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(
            outRect: android.graphics.Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State
        ) {
            super.getItemOffsets(outRect, view, parent, state)
            outRect.left = half
            outRect.right = half
            outRect.bottom = half
        }
    }
}

sealed class Row {
    class Header(val key: String, val title: String) : Row()
    class Tile(val level: Level, val stars: Int, val unlocked: Boolean) : Row()
}

private class LevelsAdapter(private val onPick: (Int) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<Row> = emptyList()
        private set

    fun submit(rows: List<Row>) {
        items = rows
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is Row.Header) TYPE_HEADER else TYPE_TILE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(PackHeaderView(ctx))
        } else {
            TileHolder(LevelTileView(ctx)) { id -> onPick(id) }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = items[position]) {
            is Row.Header -> (holder as HeaderHolder).view.title = row.title
            is Row.Tile -> {
                val h = holder as TileHolder
                h.view.number = row.level.id.toString()
                h.view.stars = row.stars
                h.view.locked = !row.unlocked
                h.levelId = row.level.id
            }
        }
    }

    private class HeaderHolder(val view: PackHeaderView) : RecyclerView.ViewHolder(view)

    private class TileHolder(val view: LevelTileView, onClick: (Int) -> Unit) :
        RecyclerView.ViewHolder(view) {
        var levelId: Int = 0

        init {
            view.setOnClickListener { onClick(levelId) }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_TILE = 1
    }
}

class PackHeaderView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        color = 0xFF151B26.toInt()
        textSize = 17f * d
        textAlign = Paint.Align.LEFT
    }

    var title: String = ""
        set(value) {
            field = value
            invalidate()
        }

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (44 * d).toInt())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            (44 * d).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        val fm = text.fontMetrics
        val baseline = height - (height - (fm.descent - fm.ascent)) / 2f - fm.descent
        canvas.drawText(title, 10f * d, baseline, text)
    }
}

class LevelTileView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val starPath = Path().apply {
        for (i in 0 until 5) {
            val a = -Math.PI / 2 + i * 2 * Math.PI / 5
            val b = a + Math.PI / 5
            val x1 = cos(a).toFloat()
            val y1 = sin(a).toFloat()
            val x2 = (cos(b) * 0.42f).toFloat()
            val y2 = (sin(b) * 0.42f).toFloat()
            if (i == 0) moveTo(x1, y1) else lineTo(x1, y1)
            lineTo(x2, y2)
        }
        close()
    }
    private val sx = springFor(DynamicAnimation.SCALE_X)
    private val sy = springFor(DynamicAnimation.SCALE_Y)

    var number: String = ""
        set(value) {
            field = value
            invalidate()
        }
    var stars: Int = 0
        set(value) {
            field = value
            invalidate()
        }
    var locked: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private fun springFor(prop: DynamicAnimation.ViewProperty): SpringAnimation {
        val force = SpringForce(1f).apply {
            stiffness = SpringForce.STIFFNESS_MEDIUM
            dampingRatio = 0.38f
        }
        return SpringAnimation(this, prop).apply { setSpring(force) }
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        val target = if (pressed) 0.935f else 1f
        // physics based press: it feels the same on 60 and 120 Hz screens
        sx.animateToFinalPosition(target)
        sy.animateToFinalPosition(target)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * 0.95f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 18f * d
        rect.set(0f, 0f, w, h)
        fill.color = if (locked) 0xF2FFFFFF.toInt() else Color.WHITE
        canvas.drawRoundRect(rect, r, r, fill)
        if (isPressed) {
            fill.color = 0x14101828
            canvas.drawRoundRect(rect, r, r, fill)
        }
        if (stars > 0 && !locked) {
            stroke.color = 0x55FFB43D
            stroke.strokeWidth = 1.8f * d
            rect.inset(1.2f * d, 1.2f * d)
            canvas.drawRoundRect(rect, r, r, stroke)
            rect.set(0f, 0f, w, h)
        }
        text.textSize = h * 0.34f
        text.color = if (locked) 0xFFB9C2D0.toInt() else 0xFF151B26.toInt()
        val fm = text.fontMetrics
        val numY = h * 0.44f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(number, w / 2f, numY, text)

        if (locked) {
            drawLock(canvas, w / 2f, h * 0.74f, h * 0.13f)
        } else {
            val sy0 = h * 0.76f
            val gap = w * 0.19f
            for (i in 0 until 3) {
                val earned = i < stars
                fill.color = if (earned) 0xFFFFB43D.toInt() else 0xFFE3E8F0.toInt()
                val size = w * 0.1f
                canvas.save()
                canvas.translate(w / 2f + (i - 1) * gap, sy0)
                canvas.scale(size, size)
                canvas.drawPath(starPath, fill)
                canvas.restore()
            }
        }
    }

    private fun drawLock(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        fill.color = 0xFFB9C2D0.toInt()
        rect.set(cx - s, cy - s * 0.25f, cx + s, cy + s * 0.85f)
        canvas.drawRoundRect(rect, s * 0.3f, s * 0.3f, fill)
        stroke.color = 0xFFB9C2D0.toInt()
        stroke.strokeWidth = max(1.5f, s * 0.28f)
        rect.set(cx - s * 0.55f, cy - s * 1.05f, cx + s * 0.55f, cy + s * 0.1f)
        canvas.drawArc(rect, 180f, 180f, false, stroke)
    }
}
