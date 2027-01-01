package com.inknote.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.*
import android.widget.*
import androidx.core.graphics.PathParser
import com.inknote.app.R

internal fun ImageView.wallpaper(theme: StudioTheme, preview: Boolean = false) {
    scaleType = ImageView.ScaleType.CENTER_CROP
    setBackgroundColor(theme.tint)
    val edge = when {
        Build.VERSION.SDK_INT < 31 && theme.blur > 0 -> 960 / (theme.blur + 1)
        preview -> 960
        else -> 2560
    }
    val key = (theme.assets["garden"] ?: theme.scene) + ":" + edge
    if (tag != key) {
        tag = key
        ThemeFiles.image(theme, "garden", edge) { if (tag == key) setImageBitmap(it) }
    }
    if (Build.VERSION.SDK_INT >= 31) {
        val amount = UiKit.dpF(context, theme.blur * if (preview) .45f else 1f)
        setRenderEffect(if (amount > 0) RenderEffect.createBlurEffect(amount, amount, Shader.TileMode.CLAMP) else null)
    }
    setColorFilter(Color.argb((100 - theme.light) * 255 / 100, 3, 29, 26))
}

internal fun ImageView.studioIcon(slot: String) {
    val theme = Themes.current ?: return
    if (slot in theme.assets) {
        ThemeFiles.image(theme, slot, 192) {
            imageTintList = null
            setImageBitmap(it)
        }
        return
    }
    if (!theme.icons) return
    val shape = when (slot) {
        "logo" -> when (theme.scene) {
            "comet" -> "M7 10L8.8 14.2L13 16L8.8 17.8L7 22L5.2 17.8L1 16L5.2 14.2ZM10 11L19 2M12 13L22 3M15 14L21 8"
            "sakura" -> "M12 11C5 6 10 1 12 3C14 1 19 6 12 11M13 12C16 4 23 8 21 11C24 13 18 18 13 12M13 13C22 14 19 22 16 20C14 23 10 18 13 13M11 13C14 20 7 23 7 20C3 21 3 14 11 13M11 12C5 18 0 13 3 11C1 7 8 5 11 12"
            else -> "M5 19C3 7 10 6 21 3C20 15 16 21 5 19M3 22L16 9M9 16L9 11M12 13L16 13"
        }
        "all" -> "M12 7Q8 4 2 5L2 19Q8 18 12 21Q16 18 22 19L22 5Q16 4 12 7L12 20M6 2L11 4M18 2L13 4"
        "recent" -> "M19 9A8 8 0 1 0 20 14M20 4L20 10L15 10M12 8L12 13L15 15"
        "star" -> "M12 21C10 18 2 14 2 8C2 2 10 2 12 7C14 2 22 2 22 8C22 14 14 18 12 21Z"
        "folder" -> "M2 7Q2 4 5 4H10L13 7H20Q22 7 22 10V18Q22 20 19 20H5Q2 20 2 18ZM2 10H22"
        "settings" -> "M5 5H21M3 12H19M5 19H21M8 2V8M16 9V15M10 16V22"
        else -> return
    }
    val size = UiKit.dp(context, 40f)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(size / 24f, size / 24f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.palette()[R.color.brand]
        style = Paint.Style.STROKE
        strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    canvas.drawPath(PathParser.createPathFromPathData(shape), paint)
    setImageBitmap(bitmap)
}

internal class GardenBanner(ctx: Context) : FrameLayout(ctx) {
    private val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private fun text() = TextView(context).apply {
        setTextColor(Color.WHITE)
        setShadowLayer(8f, 0f, 2f, 0xcc082b24.toInt())
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    private val title = text()
    private val caption = text()
    private val date = TextClock(ctx).apply {
        format12Hour = "yyyy   /   MM   /   dd"
        format24Hour = format12Hour
        setTextColor(Color.WHITE)
        setShadowLayer(5f, 0f, 1f, Color.BLACK)
        letterSpacing = .07f
        isSingleLine = true
    }
    private val stamp = ImageView(ctx)
    private val shortcut = text().apply {
        gravity = Gravity.CENTER
        letterSpacing = .05f
        paint.isFakeBoldText = true
        setShadowLayer(0f,0f,0f,Color.TRANSPARENT)
    }
    var action: ((Int) -> Unit)? = null
    private var data = StudioTheme()
    var moved: ((StudioTheme) -> Unit)? = null

    init {
        words.addView(title)
        words.addView(caption)
        addView(stamp)
        addView(words, -2, -2)
        addView(date, -2, -2)
        addView(shortcut)
        shortcut.setOnClickListener { action?.invoke(data.shortcut) }
        listOf(words, date, stamp, shortcut).forEach { draggable(it) }
    }

    fun bind(theme: StudioTheme, preview: Boolean = false) {
        data = theme
        val compact = resources.configuration.screenWidthDp < 620
        val scale = when {
            preview -> if (theme.banner < 26) .52f else .62f
            compact -> .74f
            theme.banner < 26 -> .82f
            else -> 1f
        }
        title.text = theme.title
        title.visibility = if (theme.title.isEmpty()) GONE else VISIBLE
        title.letterSpacing = .13f
        title.textSize = 39f * scale
        title.typeface = theme.typeface
        caption.text = theme.caption
        caption.visibility = if (theme.caption.isEmpty()) GONE else VISIBLE
        caption.setPadding(0, UiKit.dp(context, 8f * scale), 0, 0)
        caption.letterSpacing = .12f
        caption.textSize = 16f * scale
        caption.typeface = theme.typeface
        date.visibility = if (theme.date) VISIBLE else GONE
        date.textSize = 14f * scale
        date.typeface = theme.typeface
        stamp.visibility = if (theme.stamp && "stamp" in theme.assets) VISIBLE else GONE
        if (stamp.visibility == VISIBLE && stamp.tag != theme.assets["stamp"]) {
            stamp.tag = theme.assets["stamp"]
            ThemeFiles.image(theme, "stamp", 512) { if (stamp.tag == theme.assets["stamp"]) stamp.setImageBitmap(it) }
        }
        shortcut.visibility = if (theme.shortcut == 0) GONE else VISIBLE
        shortcut.text = context.getString(R.string.shelf_shortcut, StudioTheme.shortcuts[theme.shortcut])
        shortcut.typeface = theme.typeface
        shortcut.background = UiKit.rippleRound(context,(theme.shade and 0xffffff) or 0xc7000000.toInt(),22f,0x90ffffff.toInt(),1f)
        val buttonScale = if (preview) scale else maxOf(.95f, scale)
        shortcut.textSize = 14f * buttonScale
        shortcut.layoutParams = LayoutParams(UiKit.dp(context,112f*buttonScale),UiKit.dp(context,42f*buttonScale))
        val size = UiKit.dp(context, 98f * scale)
        stamp.layoutParams = LayoutParams(size, size)
        requestLayout()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        fun place(v: View, x: Int, y: Int) {
            v.x = (width - v.width).coerceAtLeast(0) * x / 100f
            v.y = (height - v.height).coerceAtLeast(0) * y / 100f
        }
        place(words, data.titleX, data.titleY)
        place(date, data.dateX, data.dateY)
        place(stamp, data.stampX, data.stampY)
        place(shortcut, data.actionX, data.actionY)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun draggable(child: View) {
        var dx = 0f
        var dy = 0f
        child.setOnTouchListener { view, event ->
            val notify = moved ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    dx = event.rawX - view.x
                    dy = event.rawY - view.y
                    if (view === stamp) stamp.bringToFront()
                }
                MotionEvent.ACTION_MOVE -> {
                    val w = (width - view.width).coerceAtLeast(1)
                    val h = (height - view.height).coerceAtLeast(1)
                    view.x = (event.rawX - dx).coerceIn(0f, w.toFloat())
                    view.y = (event.rawY - dy).coerceIn(0f, h.toFloat())
                    val x = (view.x * 100 / w).toInt()
                    val y = (view.y * 100 / h).toInt()
                    data = when (view) {
                        words -> data.copy(titleX = x, titleY = y)
                        date -> data.copy(dateX = x, dateY = y)
                        shortcut -> data.copy(actionX = x, actionY = y)
                        else -> data.copy(stampX = x, stampY = y)
                    }
                    notify(data)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
            }
            true
        }
    }
}

internal fun gardenHome(ctx: Context, theme: StudioTheme, outer: LinearLayout, main: LinearLayout,
                       sidebar: ScrollView, navigation: LinearLayout, shortcut: (Int) -> Unit): View {
    fun dp(value: Int) = UiKit.dp(ctx, value.toFloat())
    val scene = FrameLayout(ctx)
    val art = ImageView(ctx).apply { wallpaper(theme) }
    scene.addView(art, -1, -1)
    scene.addView(View(ctx).apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(theme.shade and 0x7fffffff, theme.shade and 0x5effffff, Color.TRANSPARENT))
    }, -1, -1)
    scene.addView(View(ctx).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x92000000.toInt(), Color.TRANSPARENT))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, -1, dp(62))
    outer.setBackgroundColor(Color.TRANSPARENT)
    val gap = dp(12)
    val radius = dp(theme.radius).toFloat()
    fun style(v: View, color: Int) {
        v.background = UiKit.roundBg(theme.panel(color), radius, 0x99ffffff.toInt(), 1)
        v.elevation = dp(theme.shadow).toFloat()
        v.clipToOutline = true
    }
    navigation.setBackgroundColor(Color.TRANSPARENT)
    style(sidebar, Palette.current[R.color.sidebar])
    (sidebar.layoutParams as LinearLayout.LayoutParams).setMargins(gap, gap, gap, gap)
    style(main, Palette.current[R.color.bar])
    outer.removeView(main)
    val banner = GardenBanner(ctx).apply { action = shortcut; bind(theme) }
    val shelf = object : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val room = MeasureSpec.getSize(widthMeasureSpec)
            val params = main.layoutParams as LayoutParams
            params.width = (room * theme.shelfFraction(room / resources.displayMetrics.density)).toInt()
            params.leftMargin = (room - params.width) * theme.shelfX / 100
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    shelf.addView(main, FrameLayout.LayoutParams(-1, -1))
    val stack = object : LinearLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val h = minOf(height * theme.banner / 100, height - dp(320))
            banner.layoutParams.height = if (h < dp(95)) 0 else h
            val showSidebar = sidebar.visibility == VISIBLE
            val params = shelf.layoutParams as LayoutParams
            params.leftMargin = if (showSidebar && theme.side == 0) 0 else gap
            params.rightMargin = if (showSidebar && theme.side == 1) 0 else gap
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    stack.orientation = LinearLayout.VERTICAL
    stack.addView(banner, -1, 0)
    stack.addView(shelf, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = gap })
    outer.addView(stack, if (theme.side == 1) 0 else outer.childCount, LinearLayout.LayoutParams(0, -1, 1f))
    scene.addView(outer, -1, -1)
    return scene
}

internal class StudioCover(private val image: Bitmap, private val theme: StudioTheme,
                           private val title: String, index: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val fraction = ((index xor (index ushr 16)) and 3) / 3f
    private val zoom = if ("cover" in theme.assets || "garden" in theme.assets) 1f else 1f + (index ushr 11 and 3) * .16f
    private var label = ""
    private var shade: Shader? = null

    override fun onBoundsChange(bounds: Rect) {
        val width = bounds.width().coerceAtLeast(1)
        val height = bounds.height().coerceAtLeast(1)
        val ratio = maxOf(width.toFloat() / image.width, height.toFloat() / image.height) * zoom
        val w = (width / ratio).toInt().coerceIn(1,image.width)
        val h = (height / ratio).toInt().coerceIn(1,image.height)
        val x = ((image.width - w) * fraction).toInt()
        val y = (image.height - h) / 2
        source.set(x,y,x+w,y+h)
        paint.typeface = theme.typeface
        paint.textSize = minOf(width,height) * .115f
        label = android.text.TextUtils.ellipsize(title,paint,width * .73f,android.text.TextUtils.TruncateAt.END).toString()
        shade = LinearGradient(0f,height*.27f,0f,height.toFloat(),theme.shade and 0xffffff, theme.shade and 0xd8ffffff.toInt(),Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width()
        val h = bounds.height()
        canvas.drawBitmap(image,source,bounds,paint)
        paint.shader = shade
        canvas.drawRect(bounds,paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        if (w > 60) {
            canvas.drawText(label, w * .53f, h * .69f, paint)
            paint.strokeWidth = maxOf(1f, w * .006f)
            canvas.drawLine(w*.45f,h*.75f,w*.61f,h*.75f,paint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
