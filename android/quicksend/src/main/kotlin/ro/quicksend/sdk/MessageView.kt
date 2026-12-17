package ro.quicksend.sdk

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService

/**
 * Draws the messages over the app, each in a window of its own: nothing in the app's screens changes,
 * and it works the same with Views and Compose. A bar leaves the rest of the app working under it.
 */
internal class MessagePresenter(private val loader: ExecutorService, private val link: (Context, String) -> Unit) {
    /** What the customer did with it, for the engine. */
    class Answers(val shown: () -> Unit, val clicked: (Int) -> Unit, val closed: () -> Unit, val dropped: () -> Unit)

    private class Showing(val message: Message, val picture: Bitmap?, val behind: Bitmap?, val answers: Answers, var dialog: MessageDialog? = null)

    private val main = Handler(Looper.getMainLooper())
    private var activity: Activity? = null
    private var current: Showing? = null

    /** From any thread. The pictures first: a message doesn't grow under the customer's finger. */
    fun show(message: Message, answers: Answers) {
        val image = message.image
        val background = message.style.backgroundImage
        if (image == null && background == null) {
            main.post { present(Showing(message, null, null, answers)) }
            return
        }
        loader.execute {
            val picture = image?.let(::load)
            val behind = background?.let(::load)
            main.post { present(Showing(message, picture, behind, answers)) }
        }
    }

    fun resumed(next: Activity) {
        activity = next
        val showing = current ?: return
        // Turned, or another screen of the app: the message goes with the customer, without counting again.
        if (showing.dialog?.host !== next) {
            showing.dialog?.leave()
            open(showing, next, again = true)
        }
    }

    fun paused(old: Activity) {
        if (activity === old) activity = null
    }

    fun destroyed(old: Activity) {
        current?.dialog?.takeIf { it.host === old }?.let {
            it.leave()
            current?.dialog = null
        }
    }

    private fun present(showing: Showing) {
        val host = activity
        // Nothing to say without its picture, or the app is not in front any more.
        if (host == null || host.isFinishing || current != null || (showing.picture == null && showing.message.title.isEmpty())) return showing.answers.dropped()
        current = showing
        if (open(showing, host, again = false)) showing.answers.shown() else {
            current = null
            showing.answers.dropped()
        }
    }

    private fun open(showing: Showing, host: Activity, again: Boolean): Boolean {
        val dialog = MessageDialog(host, showing.message, showing.picture, showing.behind, again) { button ->
            current = null
            if (button == null) showing.answers.closed() else {
                showing.answers.clicked(button.number)
                if (button.action == "link") button.url?.let { link(host, it) }
            }
        }
        return try {
            dialog.show()
            showing.dialog = dialog
            true
        } catch (_: WindowManager.BadTokenException) {
            false // the screen closed right then
        }
    }

    private fun load(url: String): Bitmap? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = IMAGE_WAIT
                readTimeout = IMAGE_WAIT
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            var sample = 1
            while (size.outWidth / (sample * 2) >= IMAGE_WIDTH) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val IMAGE_WAIT = 8_000
        private const val IMAGE_WIDTH = 1080

        /** The browser for a page, or whichever app knows the address: this one, for its own (magazin://…). */
        fun open(context: Context, url: String) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // Nobody knows the address: the app stays where it is.
            }
        }
    }
}

internal class MessageDialog(
    val host: Activity, private val message: Message, private val picture: Bitmap?, private val behind: Bitmap?, private val again: Boolean, private val finished: (Message.Button?) -> Unit,
) : Dialog(host, android.R.style.Theme_Translucent_NoTitleBar) {
    private val banner = message.shape == "banner"
    private val full = message.shape == "full"
    private val style = message.style
    private val ink = color(style.text, Color.BLACK)
    private val pad = style.padding
    private val side = when (style.align) {
        "left" -> Gravity.START
        "right" -> Gravity.END
        else -> Gravity.CENTER_HORIZONTAL
    }
    private val family: Typeface? by lazy { style.font?.let(::font) }
    private var over = false
    private lateinit var card: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(false)
        setOnCancelListener { finish(null, now = true) } // the back button
        if (banner) layBanner() else layPage()
        if (!again) {
            card.alpha = 0f
            card.translationY = if (banner) dp(if (message.position == "top") -60 else 60).toFloat() else dp(if (full) 40 else 16).toFloat()
            card.animate().alpha(1f).translationY(0f).setDuration(260).start()
        }
    }

    /** Off the screen without an answer: it goes on in another activity. */
    fun leave() {
        over = true
        if (isShowing) dismiss()
    }

    private fun finish(button: Message.Button?, now: Boolean = false) {
        if (over) return
        over = true
        val end = {
            if (isShowing) try { dismiss() } catch (_: IllegalArgumentException) {} // its screen is gone already
            finished(button)
        }
        if (now) end() else card.animate().alpha(0f).setDuration(160).withEndAction(end).start()
    }

    // The window in the middle, and the whole screen

    private fun layPage() {
        val root = FrameLayout(context)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val metrics = context.resources.displayMetrics
        val width = if (full) metrics.widthPixels else minOf(metrics.widthPixels - dp(40), dp(380))
        if (picture != null) {
            val tall = if (full) metrics.heightPixels / 2 else (width * (picture.height.toFloat() / maxOf(1, picture.width)).coerceIn(0.4f, 1.1f)).toInt()
            column.addView(image(), LinearLayout.LayoutParams(MATCH_PARENT, tall))
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or side
            setPadding(dp(pad), dp(if (picture == null) maxOf(44, pad) else pad), dp(pad), dp(pad))
        }
        title()?.let { words.addView(it, below(0)) }
        text(message.body, style.bodySize)?.let { words.addView(it, below(8)) }
        code()?.let { words.addView(it, below(14, WRAP_CONTENT)) }
        message.buttons.forEachIndexed { i, button -> words.addView(button(button, main = i == 0), below(if (i == 0) 18 else 10)) }
        // Over the whole screen, the words stay in the middle of what is left of it.
        column.addView(words, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (full) 1f else 0f))
        val scroll = ScrollView(context).apply {
            isFillViewport = full
            isVerticalScrollBarEnabled = false
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val close = closeButton(onPicture = picture != null)
        val box = FrameLayout(context).apply {
            background = paper(if (full) 0 else style.radius)
            clipToOutline = true
            if (!full) foreground = edge()
            isClickable = true
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(close, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }
        if (full) scroll.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        card = box
        root.addView(box, FrameLayout.LayoutParams(if (full) MATCH_PARENT else width, if (full) MATCH_PARENT else WRAP_CONTENT, Gravity.CENTER))
        if (!full) {
            root.setBackgroundColor(alpha(color(style.overlay, Color.BLACK), style.overlayOpacity / 100f))
            root.setOnClickListener { finish(null) }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            if (full) {
                (close.layoutParams as FrameLayout.LayoutParams).topMargin = insets.systemWindowInsetTop
                words.setPadding(words.paddingLeft, words.paddingTop, words.paddingRight, dp(pad) + insets.systemWindowInsetBottom)
                close.requestLayout()
            } else {
                root.setPadding(0, insets.systemWindowInsetTop + dp(16), 0, insets.systemWindowInsetBottom + dp(16))
            }
            insets
        }
        setContentView(root, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        window?.apply {
            setLayout(MATCH_PARENT, MATCH_PARENT)
            // Up to the edges: the colour goes under the bars of the system.
            if (Build.VERSION.SDK_INT >= 30) {
                attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
            } else {
                @Suppress("DEPRECATION")
                decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
            clearBars()
        }
        if (Build.VERSION.SDK_INT >= 28) root.accessibilityPaneTitle = message.title.ifEmpty { message.words.message }
    }

    // The bar

    private fun layBanner() {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(pad), dp(pad), dp(4), dp(pad))
        }
        if (picture != null) {
            row.addView(image().apply {
                background = rounded(Color.TRANSPARENT, 10)
                clipToOutline = true
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) })
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = side
        }
        title(lines = 3)?.let { words.addView(it, below(0)) }
        text(message.body, style.bodySize, lines = 4)?.let { words.addView(it, below(2)) }
        code()?.let { words.addView(it, below(8, WRAP_CONTENT)) }
        if (message.buttons.isNotEmpty()) {
            val buttons = LinearLayout(context).apply { gravity = side }
            message.buttons.forEachIndexed { i, button ->
                buttons.addView(button(button, main = i == 0, small = true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) })
            }
            words.addView(buttons, below(10))
        }
        row.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(closeButton(onPicture = false), LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = -dp(minOf(12, pad)) })
        row.background = paper(style.radius)
        row.foreground = edge()
        row.elevation = dp(when (style.shadow) {
            "none" -> 0
            "strong" -> 14
            else -> 6
        }).toFloat()
        val away = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // The bar itself is its first button.
                message.buttons.firstOrNull()?.takeIf { it.action == "link" }?.let { finish(it) }
                return true
            }
            override fun onFling(from: MotionEvent?, to: MotionEvent, x: Float, y: Float): Boolean {
                if (if (message.position == "top") y < -300 else y > 300) finish(null)
                return true
            }
        })
        @Suppress("ClickableViewAccessibility") // the buttons do the same
        row.setOnTouchListener { _, event -> away.onTouchEvent(event) }
        card = row
        // Room for the shadow around it, or it would be cut at the window's edge.
        val under = if (style.shadow == "strong") 60 else 28
        val root = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(under))
            addView(row, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // From Android 15, the window starts at the top of the phone: below the clock, then.
            if (message.position == "top") setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(view.paddingLeft, dp(8) + insets.systemWindowInsetTop, view.paddingRight, view.paddingBottom)
                insets
            }
        }
        val width = minOf(context.resources.displayMetrics.widthPixels, dp(504))
        setContentView(root, ViewGroup.LayoutParams(width, WRAP_CONTENT))
        window?.apply {
            // Around it, the touches and the keyboard are the app's.
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // It may reach over the phone's own bars, which would turn black under it.
            clearBars()
            setGravity((if (message.position == "top") Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL)
            setLayout(width, WRAP_CONTENT)
            if (message.position != "top") attributes = attributes.apply { y = dp(68 - under) } // above the app's tabs
        }
        row.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    /** The bars of the system stay as they are in the app: nothing is drawn behind them. */
    private fun Window.clearBars() {
        if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
        if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
        addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 35) {
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
        }
    }

    // The parts

    private fun image() = ImageView(context).apply {
        setImageBitmap(picture)
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun title(lines: Int = Int.MAX_VALUE): TextView? = text(message.title, style.titleSize, style.weight, color(style.title, ink), lines)?.apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun text(value: String, size: Int, weight: Int = 400, color: Int = ink, lines: Int = Int.MAX_VALUE): TextView? = if (value.isEmpty()) null else TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        maxLines = lines
        setLineSpacing(0f, 1.1f)
        gravity = side
        typeface = type(weight)
    }

    private fun code(): View? = message.code?.let { code ->
        text(code, if (banner) 13 else 17, 600)?.apply {
            contentDescription = "Cod de reducere: $code"
            background = Dashed(color(style.codeBorder, ink), dp(10).toFloat(), dp(1).toFloat(), dp(5).toFloat())
            if (banner) setPadding(dp(10), dp(4), dp(10), dp(4)) else setPadding(dp(16), dp(8), dp(16), dp(8))
        }
    }

    private fun button(button: Message.Button, main: Boolean, small: Boolean = false) = TextView(context).apply {
        text = button.label
        typeface = type(600)
        gravity = Gravity.CENTER
        maxLines = 2
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 13f else 16f)
        val on = color(if (main) style.buttonText else style.secondText, ink)
        setTextColor(on)
        minHeight = dp(if (small) 36 else 48)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        val shape = rounded(color(if (main) style.button else style.secondBackground, Color.TRANSPARENT), style.buttonRadius).apply {
            if (!main && style.secondBorder != null) setStroke(dp(1), color(style.secondBorder, ink))
        }
        background = RippleDrawable(ColorStateList.valueOf(alpha(on, 0.2f)), shape, rounded(Color.WHITE, style.buttonRadius))
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener {
            when (button.action) {
                "link" -> finish(button)
                "copy" -> {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cod", message.code ?: ""))
                    text = message.words.copied
                    postDelayed({ finish(button) }, 900)
                }
                else -> finish(null)
            }
        }
    }

    private fun closeButton(onPicture: Boolean) = ImageView(context).apply {
        setImageDrawable(Cross(if (onPicture) Color.WHITE else color(style.close, ink), dp(2).toFloat(), dp(if (banner) 5 else 6).toFloat(), if (onPicture) dp(15).toFloat() else 0f))
        scaleType = ImageView.ScaleType.FIT_XY
        contentDescription = message.words.close
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { finish(null) }
    }

    private fun below(gap: Int, width: Int = MATCH_PARENT) = LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { topMargin = dp(gap) }

    private fun rounded(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private fun color(hex: String?, fallback: Int): Int = try {
        if (hex == null) fallback else Color.parseColor(hex)
    } catch (_: IllegalArgumentException) {
        fallback
    }

    private fun paper(radius: Int): Drawable {
        val top = color(style.background, Color.WHITE)
        return Paper(top, color(style.backgroundTo, top), behind, alpha(top, minOf(100, style.veil) / 100f), dp(radius).toFloat())
    }

    /** Over the picture too, so not a part of the background. */
    private fun edge(): Drawable? = if (style.border == 0) null else rounded(Color.TRANSPARENT, style.radius).apply { setStroke(dp(style.border), color(style.borderColor, ink)) }

    private fun type(weight: Int): Typeface {
        val own = family
        return when {
            own != null && Build.VERSION.SDK_INT >= 28 -> Typeface.create(own, weight.coerceIn(1, 1000), false)
            own != null -> Typeface.create(own, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
            weight >= 700 -> Typeface.DEFAULT_BOLD
            weight >= 600 -> MEDIUM
            else -> Typeface.DEFAULT
        }
    }

    /** A family of Android, or the app's own from res/font: „Playfair Display” is playfair_display. */
    @Suppress("DiscouragedApi") // its name comes from the server: there is no R.font for it
    private fun font(name: String): Typeface? {
        if (name in ANDROID_FONTS) return Typeface.create(name, Typeface.NORMAL)
        if (Build.VERSION.SDK_INT < 26) return null
        val id = context.resources.getIdentifier(name.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_"), "font", context.packageName)
        return try {
            if (id == 0) null else context.resources.getFont(id)
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    private fun alpha(color: Int, part: Float) = Color.argb((255 * part).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private object AsButton : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }

    private companion object {
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val ANDROID_FONTS = setOf("serif", "sans-serif", "monospace")
    }
}

/** What the message is written on: a colour, or two, or a picture under a veil of the colour. */
private class Paper(top: Int, bottom: Int, private val picture: Bitmap?, private val veil: Int, private val radius: Float) : Drawable() {
    private val colors = intArrayOf(top, bottom)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val under = RectF()
    private var fill: Shader? = null
    private var image: Shader? = null

    override fun onBoundsChange(bounds: Rect) {
        under.set(bounds)
        fill = LinearGradient(0f, under.top, 0f, under.bottom, colors[0], colors[1], Shader.TileMode.CLAMP)
        // All of it covered, and the middle of the picture kept.
        image = picture?.let {
            val scale = maxOf(under.width() / it.width, under.height() / it.height)
            BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(under.left + (under.width() - it.width * scale) / 2, under.top + (under.height() - it.height * scale) / 2)
                })
            }
        }
    }

    override fun draw(canvas: Canvas) {
        for (shader in listOfNotNull(fill, image)) {
            paint.color = Color.BLACK
            paint.shader = shader
            canvas.drawRoundRect(under, radius, radius, paint)
        }
        if (image != null && Color.alpha(veil) > 0) {
            paint.shader = null
            paint.color = veil
            canvas.drawRoundRect(under, radius, radius, paint)
        }
    }

    /** The shadow's, and what a window's content is cut to. */
    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = 1f
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}

    @Deprecated("Asked for by Android")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** The line around the code. */
private class Dashed(color: Int, private val radius: Float, width: Float, dash: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        pathEffect = DashPathEffect(floatArrayOf(dash, dash * 0.8f), 0f)
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val half = paint.strokeWidth / 2
        canvas.drawRoundRect(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}

    @Deprecated("Asked for by Android")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** The sign that closes it, on a dark disc over a picture. */
private class Cross(color: Int, width: Float, private val arm: Float, private val disc: Float) : Drawable() {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
    }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.argb(115, 0, 0, 0) }

    override fun draw(canvas: android.graphics.Canvas) {
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        if (disc > 0) canvas.drawCircle(x, y, disc, back)
        canvas.drawLine(x - arm, y - arm, x + arm, y + arm, line)
        canvas.drawLine(x - arm, y + arm, x + arm, y - arm, line)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}

    @Deprecated("Asked for by Android")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
