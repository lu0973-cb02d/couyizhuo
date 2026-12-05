package com.kc.board.qa

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import com.kc.board.MainActivity
import com.kc.board.shared.games.ludo.LudoPiece
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import com.kc.board.ui.ImageSlot
import com.kc.board.ui.KBoardApp
import com.kc.board.ui.XIANGQI_EDGE
import com.kc.board.ui.XIANGQI_UNITS_W
import com.kc.board.ui.cropBox
import com.kc.board.ui.editorSource
import com.kc.board.ui.profilePrefs
import com.kc.board.ui.saveCroppedImage
import com.kc.board.ui.StudioCue
import com.kc.board.ui.moveCue
import java.io.File

/** Exercise the same actor-to-cue mapping the Compose table uses after an accepted action. */
internal fun verifyTableMoveCues() {
    val gomoku = TableSession(TableGame.GOMOKU)
    check(gomoku.moveCue(0) == null)
    check(gomoku.apply(TableAction.Place(7, 7)))
    check(gomoku.moveCue(0) == StudioCue.PLACE_SELF)
    check(gomoku.moveCue(1) == StudioCue.PLACE_OPPONENT)
    check(gomoku.moveCue(null) == StudioCue.PLACE_SELF)
    check(gomoku.apply(TableAction.Resign, 0) && gomoku.moveCue(0) == null)

    val chess = TableSession(TableGame.XIANGQI)
    check(chess.apply(TableAction.Move(0, 6, 0, 5)))
    check(chess.moveCue(1) == StudioCue.PLACE_OPPONENT)

    val planes = TableSession(TableGame.LUDO, 2)
    check(planes.apply(TableAction.Roll(6)) && planes.moveCue(1) == StudioCue.ROLL_DICE)
    check(planes.apply(TableAction.Fly(0)))
    check(planes.moveCue(0) == StudioCue.PLACE_SELF)
    check(TableSession.decode(planes.encode())?.moveCue(1) == StudioCue.PLACE_OPPONENT)
}

/** Exercises the actual Compose activity using Android's accessibility and touch input surfaces. */
internal fun runUiGameChecks(instrumentation: Instrumentation) {
    GameUiChecks(instrumentation).use { it.run() }
}

internal fun runUiPhotoChecks(instrumentation: Instrumentation) {
    GameUiChecks(instrumentation).photoEditorBack()
}

private class GameUiChecks(private val instrumentation: Instrumentation) : AutoCloseable {
    private val app = instrumentation.targetContext
    private val ui = instrumentation.uiAutomation
    private val preferences = app.getSharedPreferences("kboard.settings", Context.MODE_PRIVATE)
    private val prefsTouched = buildSet {
        addAll(listOf("theme", "motion", "aiDefault"))
        // Table options change what a tap does (preview + confirm), so the scenarios start from the defaults.
        addAll(listOf(com.kc.board.ui.TablePrefs.LUDO_TAP_TO_MOVE, com.kc.board.ui.TablePrefs.GOMOKU_CONFIRM,
            com.kc.board.ui.TablePrefs.XIANGQI_CONFIRM, com.kc.board.ui.TablePrefs.GOMOKU_NUMBERS))
        for (game in TableGame.entries) {
            addAll(
                listOf(
                        "table.1.",
                        "ai.",
                        "seat.",
                        "difficulty.",
                        "players.",
                        "revision.",
                        "finished.",
                        "scored.",
                        "deal.1.",
                        "deal.setup.",
                    )
                    .map { it + game.name }
            )
            for (mode in listOf("ai", "local")) for (n in 1..5) add("score.${game.name}.$mode.$n")
        }
    }
    private val previous = preferences.all.filterKeys { it in prefsTouched }
    @Volatile private var foreground: Activity? = null
    @Volatile private var resumes = 0
    private val application = app.applicationContext as Application
    private val activities =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) {
                    foreground = activity
                    resumes++
                }
            }

            override fun onActivityPaused(activity: Activity) {
                if (foreground === activity) foreground = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

            override fun onActivityStarted(activity: Activity) {}

            override fun onActivityStopped(activity: Activity) {}

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

            override fun onActivityDestroyed(activity: Activity) {
                if (foreground === activity) foreground = null
            }
        }
    private var host: Activity? = null
    private val rotation: Int
        @Suppress("DEPRECATION")
        get() =
            (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation

    private val originalRotation = rotation
    private val captureFolder = File(app.cacheDir, "qa-ui-screens").apply { mkdirs() }

    fun run() {
        application.registerActivityLifecycleCallbacks(activities)
        for (name in
            listOf("01-home", "02-gomoku", "03-xiangqi", "04-flying-chess", "05-settings")) {
            File(captureFolder, "$name.png").delete()
        }
        preferences.edit().also { editor -> prefsTouched.forEach { editor.remove(it) } }.commit()
        val info = ui.serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        ui.serviceInfo = info
        val failures = mutableListOf<String>()
        fun scenario(key: String, name: String, body: () -> Unit) {
            try {
                launch()
                expect("联机对局")
                body()
                report(name)
            } catch (error: Throwable) {
                runCatching { capture("failure-" + key) }
                val detail = name + ": " + error.message
                failures += detail
                instrumentation.sendStatus(
                    0,
                    Bundle().apply { putString("stream", "UI FAIL $detail\n") },
                )
            }
        }
        scenario("home", "主页") { capture("01-home") }
        scenario("gomoku", "五子棋双人、旋转、坐标落子、人机与认输", ::gomoku)
        scenario("xiangqi", "象棋双人选子、电脑应手与整回合撤销", ::chess)
        scenario("flight", "飞行棋掷骰、选机、起飞、机队电脑与整回合撤销", ::flight)
        scenario("settings", "主题持久化与设置返回") {
            tap("设置，个人资料")
            tap("宣纸")
            waitFor("paper theme persistence") { preferences.getString("theme", null) == "PAPER" }
            capture("05-settings")
            backTo("联机对局", "设置")
        }
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }

    fun photoEditorBack() {
        launch()
        val activity = host as MainActivity
        val profile = DeviceChecks.PrivateProfile(activity, "photo-back-" + SystemClock.elapsedRealtimeNanos())
        try {
            val slot = ImageSlot.AVATAR
            val bitmap = Bitmap.createBitmap(180, 120, Bitmap.Config.ARGB_8888)
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width)
                bitmap.setPixel(x, y, android.graphics.Color.rgb(x, y, (x + y) % 256))
            saveCroppedImage(profile, slot, bitmap, cropBox(bitmap.width, bitmap.height, 1f, 1f, .5f, .5f))
            val prefs = profilePrefs(profile)
            val saved = prefs.all.toMap()
            val master = checkNotNull(editorSource(profile, slot))
            val oldBytes = master.readBytes()
            instrumentation.runOnMainSync {
                activity.setContent { CompositionLocalProvider(LocalContext provides profile) { KBoardApp() } }
            }
            tap("设置，个人资料")
            tap("编辑资料")
            tap("编辑图片")
            expect("裁切头像")
            fun descriptionBounds(label: String): Rect {
                waitFor(label) { find(label, descriptionOnly = true) != null }
                return Rect().also { checkNotNull(find(label, descriptionOnly = true)).getBoundsInScreen(it) }
            }
            fun sample(label: String): IntArray {
                val rect = descriptionBounds(label)
                val shot = checkNotNull(ui.takeScreenshot())
                val pixels = try {
                    // Hardware-backed screenshots do not support direct getPixel calls.
                    val readable = if (shot.config == Bitmap.Config.HARDWARE) checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false)) else shot
                    try {
                        IntArray(81) { i ->
                            readable.getPixel(rect.left + rect.width() * (3 + i % 9) / 14,
                                rect.top + rect.height() * (3 + i / 9) / 14)
                        }
                    } finally { if (readable !== shot) readable.recycle() }
                } finally { shot.recycle() }
                return pixels
            }
            fun distance(a: IntArray, b: IntArray): Double {
                var sum = 0
                for (i in a.indices) for (shift in listOf(0, 8, 16)) {
                    sum += kotlin.math.abs((a[i] shr shift and 255) - (b[i] shr shift and 255))
                }
                return sum / (3.0 * a.size)
            }
            fun changeSlider(slider: String, preview: String, before: IntArray): IntArray {
                val rect = descriptionBounds(slider)
                touch(rect.left + .78f * rect.width(), rect.exactCenterY())
                var after = before
                waitFor("$slider changes the preview") {
                    after = sample(preview)
                    distance(before, after) > 3.0
                }
                return after
            }
            val crop = "裁切预览，拖动可移动图片"
            val original = sample(crop)
            tap("旋转 90°")
            var rotated = original
            waitFor("rotated crop pixels") {
                rotated = sample(crop)
                distance(original, rotated) > 3.0
            }
            val zoomed = changeSlider("缩放", crop, rotated)
            tap("下一步")
            expect("调节头像")
            val adjustment = "调节预览"
            val brightened = changeSlider("明度", adjustment, sample(adjustment))
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            expect("裁切头像")
            waitFor("retained crop pixels after Android Back") { distance(zoomed, sample(crop)) <= 1.5 }
            tap("下一步")
            expect("调节头像")
            waitFor("retained brightness in the rendered photo") { distance(brightened, sample(adjustment)) <= 1.5 }
            tap("返回裁切")
            expect("裁切头像")
            waitFor("retained crop pixels after in-app Back") { distance(zoomed, sample(crop)) <= 1.5 }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitFor("back at the profile after cancel") { find("裁切头像") == null && find("编辑图片") != null }
            check(prefs.all == saved)
            check(editorSource(profile, slot) == master && master.readBytes().contentEquals(oldBytes))
            tap("编辑图片")
            waitFor("saved crop reopened with the original pixels") { distance(original, sample(crop)) <= 1.5 }
        } finally {
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
            profilePrefs(profile).edit().clear().commit()
            profile.cleanup()
        }
    }

    private fun report(message: String) {
        instrumentation.sendStatus(
            0,
            Bundle().apply { putString("stream", "UI PASS " + message + "\n") },
        )
    }

    private fun launch() {
        host =
            instrumentation.startActivitySync(
                Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
    }

    private fun gomoku() {
        tap("五子棋")
        // Same-device play no longer picks a side (1.3.1): the phone's owner holds black.
        tap("开始对局")
        expect("黑方落子")
        capture("02-gomoku")
        val bounds = bounds("五子棋棋盘")
        touch(bounds.exactCenterX(), bounds.exactCenterY())
        // Same-device Gomoku names the colour to move and who should hold the phone (1.1.2).
        expect("请将手机交给白方棋手")
        expect("白方落子")
        capture("02-gomoku")
        touch(bounds.exactCenterX(), bounds.exactCenterY())
        expect("H8 已有棋子")
        tap("对局规则")
        expect("五子棋规则")
        tap("返回")
        expect("白方落子")
        val originalOrientation = app.resources.configuration.orientation
        val rotatedOrientation =
            if (originalOrientation == Configuration.ORIENTATION_PORTRAIT)
                Configuration.ORIENTATION_LANDSCAPE
            else Configuration.ORIENTATION_PORTRAIT
        rotateAndAwait((originalRotation + 1) % 4, rotatedOrientation)
        expect("白方落子")
        rotateAndAwait(originalRotation, originalOrientation)
        expect("白方落子")
        backTo("联机对局", "白方落子")
        tap("五子棋")
        expect("白方落子")
        tap("按坐标落子")
        expect("H8 · 已有黑子")
        tap("H 列")
        tap("G 列")
        expect("G8 · 空点")
        tap("确认落子")
        expect("黑方落子")
        check(session(TableGame.GOMOKU).gomoku!!.moveCount == 2)
        capture("02-gomoku")
        tap("另开一局")
        tap("人机练习")
        tap("白棋 · 后手")
        tap("入门")
        tap("开始对局")
        expect("轮到你 · 白方")
        check(session(TableGame.GOMOKU).gomoku!!.moveCount == 1)
        tap("认输")
        tap("确认认输")
        expect("黑方获胜")
        check(session(TableGame.GOMOKU).finished)
        backTo("联机对局", "返回")
    }

    private fun chess() {
        tap("中国象棋")
        tap("开始对局")
        expect("红方行棋")
        capture("03-xiangqi")
        fun point(x: Int, y: Int) {
            val rect = bounds("象棋棋盘")
            val step = rect.width() / XIANGQI_UNITS_W
            touch(rect.left + step * (x + XIANGQI_EDGE), rect.top + step * (y + XIANGQI_EDGE))
        }
        point(0, 6)
        expect("已选兵")
        capture("03-xiangqi")
        point(0, 5)
        expect("黑方行棋")
        check(session(TableGame.XIANGQI).chess!!.ply == 1)
        tap("悔一步")
        expect("红方行棋")
        check(session(TableGame.XIANGQI).chess!!.ply == 0)
        tap("另开一局")
        tap("人机练习")
        tap("入门")
        tap("开始对局")
        expect("轮到你 · 红方")
        point(0, 6)
        expect("已选兵")
        point(0, 5)
        waitFor("chess opponent responds") { session(TableGame.XIANGQI).chess!!.ply == 2 }
        expect("红方行棋")
        tap("悔一步")
        waitFor("undo both sides to the human decision") {
            session(TableGame.XIANGQI).chess!!.ply == 0
        }
        backTo("联机对局", "返回")
    }

    private fun flight() {
        tap("飞行棋")
        tap("2 人")
        tap("开始对局")
        expect("红方掷骰")
        capture("04-flying-chess")
        tap("掷骰子")
        waitFor("random roll reaches saved table") { session(TableGame.LUDO).revision == 1 }
        check((session(TableGame.LUDO).lastAction as TableAction.Roll).value in 1..6)
        backTo("联机对局", "返回")
        // Start the remaining checks at a known, rule-validated die event.
        val fixed = TableSession(TableGame.LUDO, 2)
        check(fixed.apply(TableAction.Roll(6)))
        preferences
            .edit()
            .putString("table.1.LUDO", fixed.encode())
            .putInt("revision.LUDO", 1)
            .commit()
        launch()
        tap("飞行棋")
        expect("红方移动")
        tap("1 号机")
        expect("起飞 · 1 号机")
        capture("04-flying-chess")
        tap("起飞 · 1 号机")
        expect("红方掷骰")
        check(session(TableGame.LUDO).ludo!!.piece(0, 0)?.progress == 0)
        tap("悔一步")
        expect("红方移动")
        check(session(TableGame.LUDO).ludo!!.piece(0, 0)?.progress == LudoPiece.YARD)
        tap("另开一局")
        tap("人机练习")
        tap("2 人")
        tap("黄方")
        tap("入门")
        tap("开始对局")
        expect("黄方掷骰")
        val beforeHuman = session(TableGame.LUDO).encode()
        check(session(TableGame.LUDO).revision > 0)
        tap("掷骰子")
        tap("悔一步")
        waitFor("flying computer match restores the human decision") {
            session(TableGame.LUDO).encode() == beforeHuman
        }
        backTo("联机对局", "返回")
    }

    private fun session(game: TableGame): TableSession =
        TableSession.decode(checkNotNull(preferences.getString("table.1." + game.name, null)))!!

    private fun capture(name: String) {
        // On older Android UiAutomation.takeScreenshot may crop the physical framebuffer
        // to a smaller wm size override. SurfaceFlinger's screencap returns the full image.
        val output = File(captureFolder, "$name.png")
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("screencap -p")).use {
            source ->
            output.outputStream().use { destination -> source.copyTo(destination) }
        }
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(output.path, dimensions)
        check(dimensions.outWidth > 0 && dimensions.outHeight > 0) { "Screenshot failed: $name" }
    }

    private fun textOf(node: AccessibilityNodeInfo) =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString())

    private fun search(
        node: AccessibilityNodeInfo,
        label: String,
        prefix: Boolean,
        descriptionOnly: Boolean = false,
    ): AccessibilityNodeInfo? {
        if (
            node.isVisibleToUser &&
                (if (descriptionOnly) listOfNotNull(node.contentDescription?.toString()) else textOf(node)).any {
                    if (prefix) it.startsWith(label) else it == label
                }
        )
            return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val result = search(child, label, prefix, descriptionOnly)
            if (result != null) return result
        }
        return null
    }

    private fun find(label: String, prefix: Boolean = false, descriptionOnly: Boolean = false): AccessibilityNodeInfo? {
        ui.rootInActiveWindow?.let { active ->
            search(active, label, prefix, descriptionOnly)?.let {
                return it
            }
        }
        // A platform dialog may transiently be the top interaction window without
        // being exposed as rootInActiveWindow after a configuration change.
        for (window in ui.windows.sortedByDescending { it.layer }) {
            val root = window.root ?: continue
            if (root.packageName?.toString() != app.packageName) continue
            search(root, label, prefix, descriptionOnly)?.let {
                return it
            }
        }
        return null
    }

    /**
     * Key events (system Back) leave touch mode, and Compose may then scroll a focused control
     * into view. A heading can sit above the viewport without any change in game state, so look
     * through the scrollable page the same way [tap] does before failing.
     */
    private fun expect(label: String) {
        val scroller = PageScroller()
        waitFor(label) { find(label, true) != null || scroller.nudge() }
    }

    private inner class PageScroller {
        private var misses = 0
        private var direction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD

        private fun scroll(node: AccessibilityNodeInfo): Boolean {
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (scroll(child)) return true
            }
            return node.isScrollable && node.performAction(direction)
        }

        /** Scrolls every fifth miss and alternates direction at either end. Never satisfies a wait. */
        fun nudge(): Boolean {
            misses++
            if (misses % 5 == 0) {
                val root = ui.rootInActiveWindow
                if (root != null && !scroll(root))
                    direction =
                        if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            return false
        }
    }

    private fun bounds(label: String): Rect {
        expect(label)
        return Rect().also { checkNotNull(find(label, true)).getBoundsInScreen(it) }
    }

    private fun tap(label: String) {
        // Scrollable Compose containers can expose a partly visible action at their edge.
        // Trigger its accessibility action so the same path works with large type and rotation.
        var misses = 0
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        fun scroll(node: AccessibilityNodeInfo): Boolean {
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (scroll(child)) return true
            }
            return node.isScrollable && node.performAction(direction)
        }
        fun describe(start: AccessibilityNodeInfo?): String {
            val parts = mutableListOf<String>()
            var n = start
            var depth = 0
            while (n != null && depth++ < 4) {
                parts += "${n.className}[click=${n.isClickable},en=${n.isEnabled},chk=${n.isCheckable}/${n.isChecked},sel=${n.isSelected},acts=${n.actionList.map { it.id }}]"
                n = n.parent
            }
            return parts.joinToString(" < ")
        }
        try { tapAttempts(label, ::scroll, { misses++ }, { direction = it }, { direction }) }
        catch (e: IllegalStateException) {
            runCatching { capture("fail-tap") }
            error(e.message + " | node: " + describe(find(label)))
        }
    }

    private fun tapAttempts(
        label: String,
        scroll: (AccessibilityNodeInfo) -> Boolean,
        miss: () -> Int,
        setDirection: (Int) -> Unit,
        direction: () -> Int,
    ) {
        waitFor("button " + label) {
            val match = find(label)
            if (match == null) {
                if ((miss() + 1) % 5 == 0) {
                    val root = ui.rootInActiveWindow
                    if (root != null && !scroll(root))
                        setDirection(
                            if (direction() == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        )
                }
                return@waitFor false
            }
            // Setup dialogs remember the last choice. Compose exposes a selected radio option as
            // not clickable (it cannot be unselected), so choosing it again is already satisfied.
            var probe: AccessibilityNodeInfo? = match
            for (depth in 0..2) {
                val current = probe ?: break
                // Android 9 reports these options as a checkable View rather than a RadioButton.
                if (current.isCheckable && current.isChecked && !current.isClickable) return@waitFor true
                if (current.isClickable) break
                probe = current.parent
            }
            var node: AccessibilityNodeInfo = match
            while (!node.isClickable) node = node.parent ?: return@waitFor false
            if (!node.isEnabled || !node.isClickable) return@waitFor false
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun touch(x: Float, y: Float) {
        val start = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(ui.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
            SystemClock.sleep(50)
        }
    }

    private fun hasActivityFocus(): Boolean {
        val current = foreground ?: return false
        var focused = false
        instrumentation.runOnMainSync {
            focused =
                !current.isDestroyed &&
                    !current.isFinishing &&
                    current.hasWindowFocus() &&
                    current.window.decorView.isShown
        }
        return focused
    }

    private fun rotateAndAwait(value: Int, orientation: Int) {
        val before = resumes
        check(ui.setRotation(value))
        waitFor("new activity resumed with orientation " + orientation) {
            rotation == value &&
                resumes > before &&
                foreground?.resources?.configuration?.orientation == orientation &&
                hasActivityFocus()
        }
    }

    private fun backTo(expected: String, from: String) {
        waitFor("resumed window before system Back") {
            hasActivityFocus() && find(from, true) != null
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val checkUntil = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < checkUntil) {
            if (find(expected, true) != null) return
            SystemClock.sleep(180)
        }
        // A window can briefly lose input focus after a rotation. Retry only while
        // the exact source screen is still in the foreground; never back out of home.
        if (find(from, true) != null && hasActivityFocus()) {
            instrumentation.sendStatus(
                0,
                Bundle().apply { putString("stream", "Retried system Back from " + from + "\n") },
            )
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        expect(expected)
    }

    private var lastSystemWait = 0L

    /** A slow software-emulated OS can stall independently of the activity under test. */
    private fun resumeEmulatorSystemUi() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSystemWait < 2_500) return
        val root = ui.rootInActiveWindow ?: return
        if (root.packageName?.toString() !in setOf("android", "com.android.systemui")) return
        val titles = listOf("System UI isn't responding", "System UI isn’t responding", "系统界面无响应")
        if (titles.none { search(root, it, false) != null }) return
        val wait = listOf("Wait", "等待").firstNotNullOfOrNull { search(root, it, false) } ?: return
        val bounds = Rect().also { wait.getBoundsInScreen(it) }
        touch(bounds.exactCenterX(), bounds.exactCenterY())
        lastSystemWait = now
        instrumentation.sendStatus(
            0,
            Bundle().apply { putString("stream", "Emulator System UI dialog: selected Wait.\n") },
        )
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 70_000
        do {
            runCatching(::resumeEmulatorSystemUi)
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(180)
        } while (SystemClock.uptimeMillis() < until)
        val texts = mutableSetOf<String>()
        fun collect(node: AccessibilityNodeInfo) {
            texts.addAll(textOf(node))
            for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
        }
        ui.rootInActiveWindow?.let(::collect)
        error("Timeout awaiting " + label + ". Visible UI: " + texts.joinToString(" / ").take(700))
    }

    override fun close() {
        runCatching {
            ui.setRotation(originalRotation)
            ui.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
        (foreground ?: host)?.let { activity ->
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
        }
        application.unregisterActivityLifecycleCallbacks(activities)
        preferences
            .edit()
            .also { editor ->
                prefsTouched.forEach { editor.remove(it) }
                for ((key, value) in previous) when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                }
            }
            .commit()
    }
}
