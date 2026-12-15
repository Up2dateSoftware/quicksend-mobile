package ro.quicksend.sdk

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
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
import java.util.concurrent.ExecutorService

/**
 * Draws the messages over the app, each in a window of its own: nothing in the app's screens changes,
 * and it works the same with Views and Compose. A bar leaves the rest of the app working under it.
 */
internal class MessagePresenter(private val loader: ExecutorService, private val link: (Context, String) -> Unit) {
    /** What the customer did with it, for the engine. */
    class Answers(val shown: () -> Unit, val clicked: (Int) -> Unit, val closed: () -> Unit, val dropped: () -> Unit)

    private class Showing(val message: Message, val picture: Bitmap?, val answers: Answers, var dialog: MessageDialog? = null)

    private val main = Handler(Looper.getMainLooper())
    private var activity: Activity? = null
    private var current: Showing? = null

    /** From any thread. The picture first: a message doesn't grow under the customer's finger. */
    fun show(message: Message, answers: Answers) {
        val image = message.image
        if (image == null) {
            main.post { present(Showing(message, null, answers)) }
            return
        }
        loader.execute {
            val picture = load(image)
            main.post { present(Showing(message, picture, answers)) }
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
        val dialog = MessageDialog(host, showing.message, showing.picture, again) { button ->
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
    val host: Activity, private val message: Message, private val picture: Bitmap?, private val again: Boolean, private val finished: (Message.Button?) -> Unit,
) : Dialog(host, android.R.style.Theme_Translucent_NoTitleBar) {
    private val banner = message.shape == "banner"
    private val full = message.shape == "full"
    private val ink = color("text", Color.BLACK)
    private val paper = color("background", Color.WHITE)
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
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(if (picture == null) 44 else 18), dp(22), dp(22))
        }
        text(message.title, 20f, bold = true)?.let { words.addView(it.apply { gravity = Gravity.CENTER }, below(0)) }
        text(message.body, 16f)?.let { words.addView(it.apply { gravity = Gravity.CENTER }, below(8)) }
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
            background = rounded(paper, if (full) 0 else 20)
            clipToOutline = true
            isClickable = true
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(close, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }
        if (full) scroll.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        card = box
        root.addView(box, FrameLayout.LayoutParams(if (full) MATCH_PARENT else width, if (full) MATCH_PARENT else WRAP_CONTENT, Gravity.CENTER))
        if (!full) {
            root.setBackgroundColor(Color.argb(115, 0, 0, 0))
            root.setOnClickListener { finish(null) }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            if (full) {
                (close.layoutParams as FrameLayout.LayoutParams).topMargin = insets.systemWindowInsetTop
                words.setPadding(words.paddingLeft, words.paddingTop, words.paddingRight, dp(22) + insets.systemWindowInsetBottom)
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
                setDecorFitsSystemWindows(false)
                attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
            } else {
                @Suppress("DEPRECATION")
                decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) {
                statusBarColor = Color.TRANSPARENT
                navigationBarColor = Color.TRANSPARENT
            }
        }
        if (Build.VERSION.SDK_INT >= 28) root.accessibilityPaneTitle = message.title.ifEmpty { "Mesaj" }
    }

    // The bar

    private fun layBanner() {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(14), dp(4), dp(14))
        }
        if (picture != null) {
            row.addView(image().apply {
                background = rounded(Color.TRANSPARENT, 10)
                clipToOutline = true
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) })
        }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        text(message.title, 15f, bold = true, lines = 3)?.let { words.addView(it, below(0)) }
        text(message.body, 13f, lines = 4)?.let { words.addView(it, below(2)) }
        code()?.let { words.addView(it, below(8, WRAP_CONTENT)) }
        if (message.buttons.isNotEmpty()) {
            val buttons = LinearLayout(context)
            message.buttons.forEachIndexed { i, button ->
                buttons.addView(button(button, main = i == 0, small = true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) })
            }
            words.addView(buttons, below(10))
        }
        row.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(closeButton(onPicture = false), LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = -dp(12) })
        row.background = rounded(paper, 16)
        row.elevation = dp(6).toFloat()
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
        // Room for the shadow around it.
        val root = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(28))
            addView(row, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val width = minOf(context.resources.displayMetrics.widthPixels, dp(504))
        setContentView(root, ViewGroup.LayoutParams(width, WRAP_CONTENT))
        window?.apply {
            // Around it, the touches and the keyboard are the app's.
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity((if (message.position == "top") Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL)
            setLayout(width, WRAP_CONTENT)
            if (message.position != "top") attributes = attributes.apply { y = dp(40) } // above the app's tabs
        }
        row.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    // The parts

    private fun image() = ImageView(context).apply {
        setImageBitmap(picture)
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun text(value: String, size: Float, bold: Boolean = false, lines: Int = Int.MAX_VALUE): TextView? = if (value.isEmpty()) null else TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(ink)
        maxLines = lines
        setLineSpacing(0f, 1.1f)
        if (bold) typeface = MEDIUM
        if (bold && Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun code(): View? = message.code?.let { code ->
        text(code, if (banner) 13f else 17f, bold = true)?.apply {
            contentDescription = "Cod de reducere: $code"
            background = Dashed(alpha(ink, 0.45f), dp(10).toFloat(), dp(1).toFloat(), dp(5).toFloat())
            if (banner) setPadding(dp(10), dp(4), dp(10), dp(4)) else setPadding(dp(16), dp(8), dp(16), dp(8))
        }
    }

    private fun button(button: Message.Button, main: Boolean, small: Boolean = false) = TextView(context).apply {
        text = button.label
        typeface = MEDIUM
        gravity = Gravity.CENTER
        maxLines = 2
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 13f else 16f)
        val on = if (main) color("button_text", Color.WHITE) else ink
        setTextColor(on)
        minHeight = dp(if (small) 36 else 48)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        val shape = rounded(if (main) color("button", Color.BLACK) else Color.TRANSPARENT, if (small) 9 else 12).apply { if (!main) setStroke(dp(1), alpha(ink, 0.2f)) }
        background = RippleDrawable(ColorStateList.valueOf(alpha(on, 0.2f)), shape, rounded(Color.WHITE, if (small) 9 else 12))
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener {
            when (button.action) {
                "link" -> finish(button)
                "copy" -> {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cod", message.code ?: ""))
                    text = COPIED
                    postDelayed({ finish(button) }, 900)
                }
                else -> finish(null)
            }
        }
    }

    private fun closeButton(onPicture: Boolean) = ImageView(context).apply {
        setImageDrawable(Cross(if (onPicture) Color.WHITE else alpha(ink, 0.7f), dp(2).toFloat(), dp(if (banner) 5 else 6).toFloat(), if (onPicture) dp(15).toFloat() else 0f))
        scaleType = ImageView.ScaleType.FIT_XY
        contentDescription = "Închide"
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { finish(null) }
    }

    private fun below(gap: Int, width: Int = MATCH_PARENT) = LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { topMargin = dp(gap) }

    private fun rounded(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private fun color(key: String, fallback: Int): Int = try {
        Color.parseColor(message.colors.getValue(key))
    } catch (_: Exception) {
        fallback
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
        const val COPIED = "Copiat"
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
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
