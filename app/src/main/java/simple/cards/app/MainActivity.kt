package simple.cards.app

import android.app.AlertDialog
import android.content.*
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import com.google.zxing.common.GlobalHistogramBinarizer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

class Card(val o: JSONObject) {
    operator fun get(k: String): String = o.optString(k)
    operator fun set(k: String, v: String) { o.put(k, v) }
}

class PortraitCapture : com.journeyapps.barcodescanner.CaptureActivity()

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("cards", MODE_PRIVATE) }
    private val cards = mutableListOf<Card>()
    private val selected = mutableSetOf<String>()
    private var screen = "list"
    private var current = ""
    private var draft: Card? = null
    private var side = 0
    private var editFrom = "list"
    private var page_ = ""
    private var photoKey = ""

    private val formats = listOf("QR_CODE", "CODE_128", "EAN_13", "EAN_8", "UPC_A", "UPC_E", "CODE_39", "CODE_93", "ITF", "CODABAR", "PDF_417", "AZTEC", "DATA_MATRIX")
    private val colors = listOf("#1E5AA8", "#B3261E", "#2E7D32", "#6A1B9A", "#C25E00", "#00796B", "#AD1457", "#37474F")

    private val picker = registerForActivityResult(GetContent()) { uri ->
        if (uri != null) runCatching {
            val bmp = load(uri)
            if (photoKey == "scan") decode(bmp) else if (photoKey == "bg") {
                val f = File(filesDir, "bg_" + UUID.randomUUID() + ".jpg")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                prefs.edit().putString("bgImage", f.name).putInt("bg", 0).apply(); cleanup(); render()
            } else {
                val f = File(filesDir, UUID.randomUUID().toString() + ".jpg")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                draft?.set(photoKey, f.name)
                render()
            }
        }.onFailure { toast(t("Не удалось открыть фото", "Cannot open photo")) }
    }
    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) runCatching {
            ZipOutputStream(contentResolver.openOutputStream(uri)!!).use { zip ->
                zip.putNextEntry(ZipEntry("cards.json"))
                zip.write(JSONArray(cards.map { it.o }).toString().toByteArray())
                cards.flatMap { listOf(it["cover"], it["front"], it["back"]) }.distinct()
                    .map { File(filesDir, it) }.filter { it.isFile }.forEach { f ->
                        zip.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(zip) }
                    }
            }
        }.onSuccess { toast(t("Экспортировано", "Exported")) }.onFailure { toast(t("Ошибка экспорта", "Export failed")) }
    }
    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            var json: String? = null
            ZipInputStream(contentResolver.openInputStream(uri)!!).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "cards.json") json = zip.readBytes().decodeToString()
                    else if (e.name.matches(Regex("[A-Za-z0-9_-]+\\.jpg"))) File(filesDir, e.name).outputStream().use { zip.copyTo(it) }
                }
            }
            val a = JSONArray(json!!)
            for (i in 0 until a.length()) {
                val c = Card(a.getJSONObject(i))
                if (runCatching { Color.parseColor(c["color"]) }.isFailure) c["color"] = colors[0]
                for (k in listOf("cover", "front", "back")) if (!c[k].matches(Regex("[A-Za-z0-9_-]*(\\.jpg)?"))) c[k] = ""
                val old = cards.indexOfFirst { it["id"] == c["id"] }
                if (old < 0) cards.add(c) else cards[old] = c
            }
            persist(); cleanup(); render()
        }.onSuccess { toast(t("Импортировано", "Imported")) }.onFailure { toast(t("Не удалось импортировать ZIP", "Cannot import ZIP")) }
    }
    private val scanner = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { newCard(it, r.formatName) }
    }

    private fun t(ru: String, en: String): String {
        val l = prefs.getString("lang", "system")
        return if (l == "ru" || (l == "system" && Locale.getDefault().language == "ru")) ru else en
    }
    private val theme_ get() = prefs.getString("theme", "system")!!
    private val dark get() = theme_ == "dark" || theme_ == "amoled" ||
        (theme_ == "system" && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    private val themeId get() = if (dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar
    private val material get() = android.os.Build.VERSION.SDK_INT >= 31 && prefs.getBoolean("material", false)
    private val accent get() = if (prefs.contains("c_accent")) prefs.getInt("c_accent", 0) else if (material) getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600) else Color.parseColor(if (dark) "#A5B4FC" else "#4338CA")
    private val fabColor get() = if (prefs.contains("c_fab")) prefs.getInt("c_fab", 0) else if (material) getColor(android.R.color.system_accent1_600) else Color.parseColor("#4F46E5")
    private val bg: Int get() {
        if (prefs.contains("c_bg")) return prefs.getInt("c_bg", 0)
        val i = prefs.getInt("bg", 0)
        if (i > 0) return Color.parseColor((if (dark) listOf("#0F172A", "#1E1B4B", "#052E26", "#2A1215") else listOf("#E2E8F0", "#E0E7FF", "#DCFCE7", "#FFE4E6"))[i - 1])
        if (theme_ == "amoled") return Color.BLACK
        if (material) return getColor(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_10)
        return Color.parseColor(if (dark) "#121212" else "#FAFAFA")
    }
    private val fg: Int get() = if (prefs.contains("c_text")) prefs.getInt("c_text", 0) else if (dark) Color.WHITE else Color.parseColor("#1B1B1F")
    private fun cardColor(v: String) = runCatching { Color.parseColor(v) }.getOrDefault(Color.parseColor("#1E5AA8"))
    private fun pct(k: String) = prefs.getInt(k, 100) / 100f
    private fun round(v: View, key: String) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, dp(prefs.getInt(key, 14)).toFloat())
        }
        v.clipToOutline = true
    }

    override fun onCreate(state: Bundle?) {
        setTheme(themeId)
        super.onCreate(state)
        runCatching {
            val a = JSONArray(prefs.getString("data", "[]"))
            for (i in 0 until a.length()) cards.add(Card(a.getJSONObject(i)))
        }
        locked = state?.getBoolean("locked") ?: secureOn()
        autoPrompt = locked
        screen = state?.getString("screen") ?: "list"
        page_ = state?.getString("page") ?: ""
        if (screen == "edit") screen = "list"
        current = state?.getString("current") ?: ""
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    locked -> { finish(); return }
                    selected.isNotEmpty() -> selected.clear()
                    screen == "edit" -> screen = editFrom
                    screen == "settings" && page_ != "" -> page_ = when (page_) { "mlist", "mgrid" -> "list"; "list", "cover", "barcode", "qr", "colors" -> "custom"; else -> "" }
                    screen != "list" -> screen = "list"
                    else -> { finish(); return }
                }
                render()
            }
        })
        render()
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("locked", locked); out.putString("page", page_); out.putString("screen", screen); out.putString("current", current)
    }
    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (theme_ == "system" && screen != "edit") restart() else { setTheme(themeId); render() }
    }

    private fun persist() = prefs.edit().putString("data", JSONArray(cards.map { it.o }).toString()).apply()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(s: String, size: Float = 16f) = TextView(this).apply { text = s; textSize = size; setTextColor(fg); setPadding(dp(8), dp(8), dp(8), dp(8)) }
    private fun icon(res: Int, click: (View) -> Unit) = ImageView(this).apply {
        setImageResource(res); setColorFilter(accent); setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); setOnClickListener(click)
    }
    private fun button(s: String, click: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { click() }
        if (material) { backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(if (dark) android.R.color.system_accent2_700 else android.R.color.system_accent2_100)); setTextColor(fg) }
    }
    private fun choose(title: String, items: List<String>, pick: (Int) -> Unit) =
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> pick(i) }.show()

    private fun pickColor(title: String, start: Int, done: (Int?) -> Unit) {
        val rgb = intArrayOf(Color.red(start), Color.green(start), Color.blue(start))
        val box = column().apply { setPadding(dp(20), dp(12), dp(20), 0) }
        val swatch = TextView(this).apply { gravity = Gravity.CENTER; textSize = 18f; setHeight(dp(64)) }
        fun value() = Color.rgb(rgb[0], rgb[1], rgb[2])
        fun show() {
            swatch.setBackgroundColor(value()); swatch.text = String.format("#%06X", value() and 0xFFFFFF)
            swatch.setTextColor(if (Color.luminance(value()) > 0.4f) Color.BLACK else Color.WHITE)
        }
        box.addView(swatch)
        listOf("R", "G", "B").forEachIndexed { i, name ->
            box.addView(TextView(this).apply { text = name })
            box.addView(SeekBar(this).apply {
                max = 255; progress = rgb[i]
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, v: Int, user: Boolean) { rgb[i] = v; show() }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {}
                })
            })
        }
        show()
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> done(value()) }
            .setNeutralButton(t("По умолчанию", "Default")) { _, _ -> done(null) }
            .setNegativeButton(t("Отмена", "Cancel"), null).show()
    }
    private var lastKey = ""
    private fun hideMode() = prefs.getString("hideMode", if (prefs.getBoolean("hide", false)) "code" else "off")!!
    private var locked = false
    private var external = false
    private var prompting = false
    private var lockShown = false
    private var autoPrompt = false
    private var cancel: android.os.CancellationSignal? = null
    private var revealed = false

    private val unlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        prompting = false
        if (r.resultCode == RESULT_OK) { locked = false; render() }
    }
    private fun secureOn() = prefs.getBoolean("lock", false) && (prefs.getString("lockMethod", "system") == "system" || prefs.contains("pw_hash"))
    private fun deviceSecure() = getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure
    private fun restart() { external = true; recreate() }
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        external = true
        try { super.startActivityForResult(intent, requestCode, options) }
        catch (e: android.content.ActivityNotFoundException) { external = false; prompting = false; toast(t("Нет приложения для этого действия", "No app can handle this action")) }
    }
    override fun onStart() {
        super.onStart()
        if (external) external = false
        if (locked && !lockShown) render()
    }
    override fun onStop() {
        super.onStop()
        lockShown = false
        if (!isChangingConfigurations && !external && !prompting && secureOn()) { locked = true; autoPrompt = true }
    }

    private fun hash(pw: String, salt: ByteArray) = android.util.Base64.encodeToString(
        javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(javax.crypto.spec.PBEKeySpec(pw.toCharArray(), salt, 100000, 256)).encoded, android.util.Base64.NO_WRAP)
    private fun checkPassword(pw: String): Boolean = pw.isNotEmpty() && runCatching { verify(pw) }.getOrDefault(false)
    private fun verify(pw: String): Boolean {
        val salt = android.util.Base64.decode(prefs.getString("pw_salt", "")!!, android.util.Base64.NO_WRAP)
        return java.security.MessageDigest.isEqual(hash(pw, salt).toByteArray(), prefs.getString("pw_hash", "")!!.toByteArray())
    }
    private fun passwordField(hint: String) = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; this.hint = hint
    }
    private fun changePassword(done: (Boolean) -> Unit) {
        val had = prefs.contains("pw_hash")
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), 0) }
        val old = passwordField(t("Текущий пароль", "Current password"))
        val one = passwordField(t("Новый пароль", "New password"))
        val two = passwordField(t("Повторите пароль", "Repeat password"))
        if (had) box.addView(old)
        box.addView(one); box.addView(two)
        val dialog = AlertDialog.Builder(this).setTitle(t("Пароль", "Password")).setView(box)
            .setPositiveButton("OK", null).setNegativeButton(t("Отмена", "Cancel")) { _, _ -> done(false) }
            .setOnCancelListener { done(false) }.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pw = one.text.toString()
            when {
                had && !checkPassword(old.text.toString()) -> toast(t("Неверный текущий пароль", "Wrong current password"))
                pw.length < 4 -> toast(t("Минимум 4 символа", "At least 4 characters"))
                pw != two.text.toString() -> toast(t("Пароли не совпадают", "Passwords do not match"))
                else -> {
                    val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
                    prefs.edit().putString("pw_salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)).putString("pw_hash", hash(pw, salt)).apply()
                    dialog.dismiss(); done(true)
                }
            }
        }
    }
    private fun enableLock(done: () -> Unit) {
        fun on() { prefs.edit().putBoolean("lock", true).apply(); done() }
        if (prefs.getString("lockMethod", "system") == "system") {
            if (deviceSecure()) on() else toast(t("Сначала задайте блокировку экрана телефона или выберите пароль приложения", "Set a phone screen lock first, or pick the app password"))
        } else if (prefs.contains("pw_hash")) on() else changePassword { if (it) on() }
    }
    private fun credentialIntent() = getSystemService(android.app.KeyguardManager::class.java).createConfirmDeviceCredentialIntent("Cards", null)
    private fun authenticate(force: Boolean = false) {
        if (!locked || isFinishing || isDestroyed) return
        if (prompting && !force) return
        cancel?.cancel(); cancel = null
        if (!deviceSecure()) { locked = false; render(); return }
        prompting = true
        fun fallback() {
            val intent = runCatching { credentialIntent() }.getOrNull()
            if (intent != null) runCatching { unlock.launch(intent) }.onFailure { prompting = false } else prompting = false
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val ok = runCatching {
                val signal = android.os.CancellationSignal().also { cancel = it }
                val auth = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                android.hardware.biometrics.BiometricPrompt.Builder(this).setTitle("Cards").setAllowedAuthenticators(auth).build()
                    .authenticate(signal, mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(r: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                            prompting = false
                            if (!isFinishing && !isDestroyed) { locked = false; render() }
                        }
                        override fun onAuthenticationError(code: Int, msg: CharSequence?) { prompting = false }
                    })
            }.isSuccess
            if (!ok) fallback()
        } else fallback()
    }
    private fun showLock() {
        val root = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(bg) }
        val box = column().apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0) }
        box.addView(text("Cards", 28f).apply { typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER })
        if (prefs.getString("lockMethod", "system") == "system") {
            box.addView(button(t("Разблокировать", "Unlock")) { authenticate(true) })
            if (autoPrompt) { autoPrompt = false; window.decorView.post { authenticate() } }
        } else {
            val field = passwordField(t("Пароль", "Password")).apply { setTextColor(fg) }
            var busy = false
            fun submit() {
                val typed = field.text.toString()
                if (busy || typed.isEmpty()) { if (typed.isEmpty()) toast(t("Введите пароль", "Enter the password")); return }
                busy = true
                Thread {
                    val ok = checkPassword(typed)
                    runOnUiThread {
                        busy = false
                        if (ok) { locked = false; render() }
                        else { field.setText(""); toast(t("Неверный пароль", "Wrong password")) }
                    }
                }.start()
            }
            field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            field.setOnEditorActionListener { _, _, _ -> submit(); true }
            box.addView(field); box.addView(button(t("Войти", "Unlock")) { submit() })
        }
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
        lockShown = true
        setContentView(root)
        window.statusBarColor = bg; window.navigationBarColor = bg
        window.decorView.setBackgroundColor(bg)
        window.decorView.systemUiVisibility = if (Color.luminance(bg) > 0.5f) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
    }

    private fun render() {
        if (locked) { showLock(); return }
        lockShown = false
        if (screen != "view") revealed = false
        val root = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(bg) }
        val image = prefs.getString("bgImage", "")!!
        if (image.isNotEmpty()) {
            root.addView(ImageView(this).apply { setImageBitmap(BitmapFactory.decodeFile(File(filesDir, image).path)); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
            root.addView(View(this).apply { setBackgroundColor(bg and 0x00FFFFFF or (0x99 shl 24)) })
        }
        requestedOrientation = if (prefs.getBoolean("portrait", true)) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val page = column().apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun title(s: String) = bar.addView(text(s, 24f).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(bar)
        val body = column()
        page.addView(ScrollView(this).apply { addView(body); isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page)
        val card = cards.find { it["id"] == current }
        if (screen == "view" && card == null) screen = "list"
        when (screen) {
            "list" -> list(root, bar, body, ::title)
            "view" -> view(card!!, bar, body, ::title)
            "edit" -> edit(draft!!, body, ::title)
            "settings" -> settings(body, ::title)
        }
        window.attributes = window.attributes.apply { screenBrightness = if (screen == "view" && prefs.getBoolean("bright", true)) 1f else -1f }
        setContentView(root)
        window.statusBarColor = bg; window.navigationBarColor = bg
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        window.decorView.setBackgroundColor(bg)
        window.decorView.systemUiVisibility = if (Color.luminance(bg) > 0.5f) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        val key = "$screen/$page_/$current"
        val duration = prefs.getInt("anim", 0)
        if (duration > 0 && lastKey.isNotEmpty() && key != lastKey) {
            page.alpha = 0f; page.translationX = dp(48).toFloat()
            page.animate().alpha(1f).translationX(0f).setDuration(duration.toLong()).start()
        }
        lastKey = key
    }

    private fun list(root: FrameLayout, bar: LinearLayout, body: LinearLayout, title: (String) -> Unit) {
        val grid = prefs.getBoolean("grid", false)
        fun header() {
        bar.removeAllViews()
        if (selected.isEmpty()) {
            title("Cards")
            bar.addView(icon(if (grid) R.drawable.ic_list else R.drawable.ic_grid) { prefs.edit().putBoolean("grid", !grid).apply(); render() })
            bar.addView(icon(R.drawable.ic_settings) { page_ = ""; screen = "settings"; render() })
        } else {
            title(selected.size.toString())
            val chosen = cards.filter { it["id"] in selected }
            val allFav = chosen.all { it.o.optBoolean("fav") }
            bar.addView(icon(if (allFav) R.drawable.ic_star else R.drawable.ic_star_border) { chosen.forEach { it.o.put("fav", !allFav) }; selected.clear(); persist(); render() })
            if (chosen.size == 1) bar.addView(icon(R.drawable.ic_edit) { selected.clear(); startEdit(chosen[0]) })
            bar.addView(icon(R.drawable.ic_delete) { delete(chosen) })
        }
        }
        header()
        var row: LinearLayout? = null
        val order = cards.sortedByDescending { it.o.optBoolean("fav") }
        val cells = mutableListOf<FrameLayout>()
        val tiles = mutableMapOf<String, View>()
        val count = columns(grid)
        val scroll = body.parent as ScrollView
        body.clipChildren = false
        scroll.clipChildren = false; scroll.clipToPadding = false
        (scroll.parent as ViewGroup).let { it.clipChildren = false; it.clipToPadding = false }
        root.clipChildren = false

        // Своё перетаскивание: сами плитки едут за пальцем, без системной тени.
        var held = ""
        var plan = order
        var target = -1
        var moved = false
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        fun slot(i: Int): Pair<Int, Int> {
            val cell = cells[i]
            val line = cell.parent as View
            return (line.left + cell.left) to (line.top + cell.top)
        }
        fun settle(id: String, to: Int) {
            val from = order.indexOfFirst { it["id"] == id }
            tiles.getValue(id).animate()
                .translationX((slot(to).first - slot(from).first).toFloat())
                .translationY((slot(to).second - slot(from).second).toFloat())
                .scaleX(1f).scaleY(1f).alpha(if (id in selected) 0.6f else 1f)
                .setDuration(200).start()
        }
        fun drag(rawX: Float, rawY: Float) {
            val at = IntArray(2); body.getLocationOnScreen(at)
            val x = rawX - at[0]
            val y = rawY - at[1]
            val dx = x - startX
            val dy = y - startY
            if (!moved && kotlin.math.hypot(dx, dy) < dp(8)) return
            moved = true
            tiles[held]?.let { it.animate().cancel(); it.translationX = dx; it.translationY = dy }
            val k = cells.indices.firstOrNull { val p = slot(it); x >= p.first && x < p.first + cells[it].width && y >= p.second && y < p.second + cells[it].height }
            if (k != null && k != target) {
                target = k
                val card = order.first { it["id"] == held }
                val next = order.filter { it["id"] != held }.toMutableList()
                next.add(k.coerceIn(0, next.size), card)
                plan = next.sortedByDescending { it.o.optBoolean("fav") }
                plan.forEachIndexed { to, c -> if (c["id"] != held) settle(c["id"], to) }
            }
            val edge = IntArray(2); scroll.getLocationOnScreen(edge)
            if (rawY - edge[1] < dp(80)) scroll.scrollBy(0, -dp(10)) else if (rawY - edge[1] > scroll.height - dp(80)) scroll.scrollBy(0, dp(10))
        }
        fun drop() {
            val id = held
            held = ""
            if (moved) {
                plan.forEachIndexed { to, c -> settle(c["id"], to) }
                cards.clear(); cards.addAll(plan); persist()
            } else tiles[id]?.animate()?.scaleX(1f)?.scaleY(1f)?.alpha(if (id in selected) 0.6f else 1f)?.setDuration(150)?.start()
            window.decorView.postDelayed({ render() }, if (moved) 230L else 170L)
        }

        order.forEachIndexed { i, c ->
            val tile = tile(c, 0)
            tiles[c["id"]] = tile
            if (c["id"] in selected) { tile.alpha = 0.6f; decorate(tile, c, true, "listRadius") }
            tile.setOnClickListener {
                if (selected.isEmpty()) { current = c["id"]; side = 0; screen = "view" }
                else if (!selected.remove(c["id"])) selected.add(c["id"])
                render()
            }
            // одно зажатие: выделяет и сразу даёт тащить всю выделенную группу
            tile.setOnLongClickListener {
                val fresh = selected.isEmpty()
                if (fresh) selected.add(c["id"])
                held = c["id"]
                plan = order; target = i; moved = false
                val at = IntArray(2); body.getLocationOnScreen(at)
                startX = downX - at[0]; startY = downY - at[1]
                body.requestDisallowInterceptTouchEvent(true)
                tile.alpha = 0.85f
                if (fresh) decorate(tile, c, true, "listRadius")
                tile.scaleX = 1.06f; tile.scaleY = 1.06f
                tile.translationZ = dp(10).toFloat()
                cells[i].translationZ = dp(10).toFloat()
                (cells[i].parent as View).translationZ = dp(10).toFloat()
                if (fresh) header()
                true
            }
            tile.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.rawX; downY = e.rawY }
                if (held != c["id"]) false else {
                    if (e.actionMasked == MotionEvent.ACTION_MOVE) drag(e.rawX, e.rawY)
                    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) drop()
                    true
                }
            }
            if (i % count == 0) row = LinearLayout(this).also { it.clipChildren = false; body.addView(it) }
            cells.add(addCell(row!!, tile, grid).also { it.clipChildren = false })
            if (i == order.size - 1) repeat(count - 1 - i % count) { row!!.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        }
        val fab = ImageView(this).apply {
            setImageResource(R.drawable.ic_add); setColorFilter(Color.WHITE); setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fabColor) }
            setOnClickListener {
                choose(t("Добавить карту", "Add card"), listOf(t("Камерой", "Camera"), t("Вручную", "Manually"), t("Из фото", "From photo"))) {
                    when (it) {
                        0 -> scanner.launch(ScanOptions().setCaptureActivity(PortraitCapture::class.java).setOrientationLocked(true).setBeepEnabled(false).setPrompt(""))
                        1 -> newCard("", "CODE_128")
                        else -> { photoKey = "scan"; picker.launch("image/*") }
                    }
                }
            }
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(20), dp(24)) })
    }

    // Обложка или фото; если их нет — цветной блок с названием.
    private fun tile(c: Card, height: Int, key: String = "cover", fit: Boolean = false): View {
        val name = c[key].ifEmpty { if (key == "cover") c["front"] else "" }
        if (name.isNotEmpty()) return ImageView(this).apply {
            setImageBitmap(BitmapFactory.decodeFile(File(filesDir, name).path))
            scaleType = if (fit && key != "cover") ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            round(this, if (fit) "radius" else "listRadius")
            decorate(this, c, false, "listRadius")
        }
        return text(c["name"], 20f).apply {
            decorate(this, c, false, "listRadius")
            gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(prefs.getInt(if (fit) "radius" else "listRadius", 14)).toFloat(); setColor(cardColor(c["color"])) }
        }
    }

    private fun view(c: Card, bar: LinearLayout, body: LinearLayout, title: (String) -> Unit) {
        title(c["name"])
        bar.addView(icon(R.drawable.ic_more) { anchor ->
            PopupMenu(this, anchor).apply {
                menu.add(0, 0, 0, t("Редактировать", "Edit"))
                menu.add(0, 1, 1, if (c.o.optBoolean("fav")) t("Убрать из избранного", "Remove from favorites") else t("Добавить в избранное", "Add to favorites"))
                menu.add(0, 2, 2, t("Удалить", "Delete"))
                setOnMenuItemClickListener {
                    when (it.itemId) {
                        0 -> startEdit(c)
                        1 -> { c.o.put("fav", !c.o.optBoolean("fav")); persist(); render() }
                        else -> delete(listOf(c))
                    }
                    true
                }
            }.show()
        })
        val sides = listOf("cover", "front", "back").filter { c[it].isNotEmpty() }
        val top = tile(c, 220, sides.getOrElse(side % maxOf(sides.size, 1)) { "cover" }, true)
        if (sides.size > 1) top.setOnLongClickListener { side++; render(); true }
        body.addView(top, coverParams())
        for (n in listOf("", "2")) {
            val code = c["code$n"]
            if (code.isEmpty()) continue
            if (hideMode() == "code" && !revealed) {
                body.addView(text(t("Код скрыт. Нажмите, чтобы показать", "Code hidden. Tap to show"), 18f).apply {
                    gravity = Gravity.CENTER; setPadding(dp(16), dp(32), dp(16), dp(32))
                    background = GradientDrawable().apply { cornerRadius = dp(prefs.getInt("barRadius", 14)).toFloat(); setColor(Color.argb(60, 128, 128, 128)) }
                    setOnClickListener { revealed = true; render() }
                }, codeParams(c["format$n"]).apply { height = -2 })
                continue
            }
            val field = codeField(code, c["format$n"], hideMode() != "number")
            val copy = Runnable {
                field.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("card", code))
                toast(t("Номер скопирован", "Number copied"))
            }
            var y = 0f
            if (hideMode() != "number") field.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { y = e.rawY; v.parent.requestDisallowInterceptTouchEvent(true); v.postDelayed(copy, 1000) }
                    MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(e.rawY - y) > dp(24)) v.removeCallbacks(copy)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.removeCallbacks(copy)
                }
                true
            }
            body.addView(field, codeParams(c["format$n"]))
        }
    }

    // Жёлтая звезда избранного и рамка выделения.
    private fun decorate(v: View, c: Card, chosen: Boolean, radiusKey: String) {
        val layers = mutableListOf<android.graphics.drawable.Drawable>()
        if (chosen) layers.add(GradientDrawable().apply { cornerRadius = dp(prefs.getInt(radiusKey, 14)).toFloat(); setStroke(dp(4), prefs.getInt("c_frame", accent)) })
        val fav = c.o.optBoolean("fav")
        if (fav) layers.add(getDrawable(R.drawable.ic_star)!!.mutate().apply { setTint(prefs.getInt("c_star", Color.parseColor("#FFC107"))) })
        if (layers.isEmpty()) return
        v.foreground = android.graphics.drawable.LayerDrawable(layers.toTypedArray()).apply {
            if (fav) {
                val i = layers.size - 1
                setLayerSize(i, dp(22), dp(22)); setLayerGravity(i, Gravity.TOP or Gravity.LEFT); setLayerInset(i, dp(8), dp(8), 0, 0)
            }
        }
    }
    private fun columns(grid: Boolean): Int {
        val base = if (grid) 2 else 1
        if (!prefs.getBoolean("flow", true)) return base
        return maxOf(base, (resources.displayMetrics.widthPixels - dp(32)) / listSize(grid).first)
    }
    private fun addCell(row: LinearLayout, tile: View, grid: Boolean): FrameLayout {
        val count = columns(grid)
        var w = listSize(grid).first
        if (count > 1) w = minOf(w, (resources.displayMetrics.widthPixels - dp(32)) / count - dp(6))
        val cell = FrameLayout(this).apply { addView(tile, FrameLayout.LayoutParams(w, (w / 1.586f).toInt(), Gravity.CENTER)) }
        row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(6), 0, dp(6)) })
        return cell
    }
    // Пропорции банковской карты 1.586 : 1.
    private fun listSize(grid: Boolean): Pair<Int, Int> {
        val m = resources.displayMetrics
        val all = minOf(m.widthPixels, m.heightPixels) - dp(32)
        val w = ((if (grid) all / 2 - dp(6) else all) * pct(if (grid) "gridW" else "listW")).toInt()
        return w to (w / 1.586f).toInt()
    }
    private fun isSquare(format: String) = format == "QR_CODE" || format == "AZTEC" || format == "DATA_MATRIX"
    private fun coverParams(): LinearLayout.LayoutParams {
        val m = resources.displayMetrics
        val w = ((minOf(m.widthPixels, m.heightPixels) - dp(32)) * pct("coverW")).toInt()
        return LinearLayout.LayoutParams(w, (w / 1.586f).toInt()).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }
    private fun codeParams(format: String): LinearLayout.LayoutParams {
        val m = resources.displayMetrics
        val part = if (isSquare(format)) prefs.getInt("qrW", 80) else prefs.getInt("barW", 100)
        return LinearLayout.LayoutParams((minOf(m.widthPixels, m.heightPixels) - dp(32)) * part / 100, -2).apply { topMargin = dp(16); gravity = Gravity.CENTER_HORIZONTAL }
    }
    private fun codeField(code: String, format: String, showNumber: Boolean = true) = column().apply {
        setBackgroundColor(Color.WHITE); setPadding(dp(8), dp(8), dp(8), dp(if (showNumber) 4 else 8)); round(this, if (isSquare(format)) "qrRadius" else "barRadius")
        runCatching { draw(code, format) }.onSuccess { b ->
            val image = ImageView(context).apply {
                setImageBitmap(b)
                if (isSquare(format) || format == "PDF_417") adjustViewBounds = true else scaleType = ImageView.ScaleType.FIT_XY
            }
            val h = if (isSquare(format) || format == "PDF_417") -2 else dp(prefs.getInt("barH", 130))
            addView(image, LinearLayout.LayoutParams(-1, h))
        }
        if (showNumber) addView(text(code, 20f).apply { gravity = Gravity.CENTER; setTextColor(Color.BLACK) })
    }

    private fun settings(body: LinearLayout, title: (String) -> Unit) {
        val names = mapOf("" to t("Настройки", "Settings"), "general" to t("Общие", "General"), "custom" to t("Кастомизация", "Customization"),
            "list" to t("Карты на главном экране", "Cards on main screen"), "mlist" to t("Список", "List"), "mgrid" to t("Сетка", "Grid"), "cover" to t("Обложка", "Cover"), "barcode" to t("Штрихкод", "Barcode"), "qr" to t("QR-код", "QR code"), "colors" to t("Цвета элементов", "Element colors"), "security" to t("Безопасность", "Security"))
        title(names[page_]!!)
        fun row(label: String, click: () -> Unit) = body.addView(text(label, 18f).apply { setPadding(dp(8), dp(18), dp(8), dp(18)); setOnClickListener { click() } })
        fun open(id: String) = row(names[id]!! + "  ›") { page_ = id; render() }
        fun option(label: String, key: String, values: List<String>, labels: List<String>) =
            row(label + ": " + labels[values.indexOf(prefs.getString(key, "system"))]) {
                choose(label, labels) { prefs.edit().putString(key, values[it]).apply(); restart() }
            }
        fun toggle(label: String, key: String, def: Boolean, enabled: Boolean = true) = body.addView(Switch(this).apply {
            text = label; textSize = 18f; setTextColor(fg); isChecked = prefs.getBoolean(key, def); isEnabled = enabled
            setPadding(dp(8), dp(18), dp(8), dp(18))
            if (material) thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply(); render() }
        })
        val preview = column()
        fun show() {
            preview.removeAllViews()
            if (page_ == "mlist" || page_ == "mgrid") {
                val grid = page_ == "mgrid"
                val c = cards.firstOrNull() ?: Card(JSONObject().put("name", t("Пример", "Sample")).put("color", colors[0]))
                val line = LinearLayout(this)
                for (i in 0 until columns(grid)) addCell(line, tile(Card(JSONObject().put("name", (i + 1).toString()).put("color", colors[0])), 0), grid)
                preview.addView(line, LinearLayout.LayoutParams(-1, -2))
            } else if (page_ == "cover") {
                val c = cards.find { it["cover"].isNotEmpty() || it["front"].isNotEmpty() } ?: cards.firstOrNull()
                    ?: Card(JSONObject().put("name", t("Пример", "Sample")).put("color", colors[0]))
                preview.addView(tile(c, 220, "cover", true), coverParams())
            } else {
                val qr = page_ == "qr"
                var code = "1234567890"
                var format = if (qr) "QR_CODE" else "CODE_128"
                cards.flatMap { listOf(it["code"] to it["format"], it["code2"] to it["format2"]) }
                    .find { it.first.isNotEmpty() && isSquare(it.second) == qr }?.let { code = it.first; format = it.second }
                preview.addView(codeField(code, format), codeParams(format))
            }
        }
        fun slider(label: String, key: String, from: Int, to: Int, def: Int) {
            val caption = text("$label: ${prefs.getInt(key, def)}")
            body.addView(caption)
            body.addView(SeekBar(this).apply {
                min = from; max = to; progress = prefs.getInt(key, def)
                if (material) { thumbTintList = android.content.res.ColorStateList.valueOf(accent); progressTintList = thumbTintList }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                        if (user) { prefs.edit().putInt(key, value).apply(); caption.text = "$label: $value"; show() }
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {}
                })
            })
        }
        when (page_) {
            "" -> {
                option(t("Язык", "Language"), "lang", listOf("system", "ru", "en"), listOf(t("Система", "System"), "Русский", "English"))
                open("general"); open("custom"); open("security")
            }
            "general" -> {
                toggle(t("Не поворачивать экран", "Don't rotate screen"), "portrait", true)
                toggle(t("Несколько карт в ряд при малом размере", "Several small cards per row"), "flow", true)
                row(t("Экспорт в ZIP", "Export to ZIP")) { exporter.launch("cards.zip") }
                row(t("Импорт из ZIP", "Import from ZIP")) { importer.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
                toggle(t("Яркость на максимум при показе карты", "Max brightness on card screen"), "bright", true)
            }
            "custom" -> {
                option(t("Тема", "Theme"), "theme", listOf("system", "dark", "light", "amoled"), listOf(t("Система", "System"), t("Тёмная", "Dark"), t("Светлая", "Light"), "AMOLED"))
                toggle(t("Цвета Material You (Android 12+)", "Material You colors (Android 12+)"), "material", false, android.os.Build.VERSION.SDK_INT >= 31)
                row(t("Фон", "Background")) {
                    val list = t("По умолчанию,Сланец,Индиго,Зелёный,Розовый,Своё фото,Свой цвет", "Default,Slate,Indigo,Green,Rose,Photo,Custom color").split(",")
                    choose(t("Фон", "Background"), list) {
                        if (it == 5) { prefs.edit().remove("c_bg").apply(); photoKey = "bg"; picker.launch("image/*") }
                        else if (it == 6) pickColor(t("Фон", "Background"), bg) { color ->
                            val edit = prefs.edit().remove("bgImage").putInt("bg", 0)
                            if (color == null) edit.remove("c_bg") else edit.putInt("c_bg", color)
                            edit.apply(); cleanup(); render()
                        }
                        else { prefs.edit().putInt("bg", it).remove("bgImage").remove("c_bg").apply(); cleanup(); render() }
                    }
                }
                open("colors"); open("list"); open("cover"); open("barcode"); open("qr")
                slider(t("Анимация переходов, мс (0 — выкл.)", "Transition animation, ms (0 = off)"), "anim", 0, 500, 0)
            }
            "list" -> { open("mlist"); open("mgrid") }
            "security" -> {
                val on = prefs.getBoolean("lock", false)
                val system = prefs.getString("lockMethod", "system") == "system"
                row(t("Вход в приложение: ", "App lock: ") + if (on) t("вкл", "on") else t("выкл", "off")) {
                    if (on) { prefs.edit().putBoolean("lock", false).apply(); render() } else enableLock { render() }
                }
                row(t("Способ: ", "Method: ") + if (system) t("биометрия / PIN устройства", "biometrics / device PIN") else t("пароль приложения", "app password")) {
                    choose(t("Способ", "Method"), listOf(t("Пароль приложения", "App password"), t("Биометрия / PIN устройства", "Biometrics / device PIN"))) { i ->
                        val method = if (i == 0) "password" else "system"
                        val set = { prefs.edit().putString("lockMethod", method).apply(); render() }
                        if (method == "system" && !deviceSecure()) toast(t("Сначала задайте блокировку экрана телефона", "Set a phone screen lock first"))
                        else if (method == "password" && !prefs.contains("pw_hash")) changePassword { if (it) set() }
                        else set()
                    }
                }
                if (!system) row(t("Сменить пароль", "Change password")) { changePassword { render() } }
                val keys = listOf("off", "code", "number")
                val short = listOf(t("выкл", "off"), t("скрывать код", "hide code"), t("скрывать номер карты", "hide card number"))
                row(t("Скрытие: ", "Hiding: ") + short[keys.indexOf(hideMode())]) {
                    choose(t("Скрытие при показе карты", "Hiding on the card screen"), listOf(t("Выкл", "Off"),
                        t("Скрывать код (показ по нажатию)", "Hide code (tap to show)"),
                        t("Скрывать номер карты (виден только штрих/QR)", "Hide card number (only the barcode/QR is shown)"))) {
                        prefs.edit().putString("hideMode", keys[it]).apply(); render()
                    }
                }
            }
            "colors" -> {
                val items = listOf(Triple("c_text", t("Текст", "Text"), fg), Triple("c_accent", t("Значки", "Icons"), accent),
                    Triple("c_fab", t("Кнопка +", "+ button"), fabColor), Triple("c_frame", t("Рамка выделения", "Selection frame"), prefs.getInt("c_frame", accent)),
                    Triple("c_star", t("Звезда избранного", "Favorite star"), prefs.getInt("c_star", Color.parseColor("#FFC107"))))
                items.forEach { (key, label, now) ->
                    row("●  $label") {
                        pickColor(label, now) { color ->
                            if (color == null) prefs.edit().remove(key).apply() else prefs.edit().putInt(key, color).apply()
                            render()
                        }
                    }
                    (body.getChildAt(body.childCount - 1) as TextView).setTextColor(now)
                }
            }
            "mlist", "mgrid" -> {
                slider(t("Размер, %", "Size, %"), if (page_ == "mgrid") "gridW" else "listW", 30, 100, 100)
                slider(t("Закругление краёв", "Corner radius"), "listRadius", 0, 32, 14)
            }
            "cover" -> {
                slider(t("Размер, %", "Size, %"), "coverW", 50, 100, 100)
                slider(t("Закругление краёв", "Corner radius"), "radius", 0, 32, 14)
            }
            "barcode" -> {
                slider(t("Ширина, %", "Width, %"), "barW", 50, 100, 100)
                slider(t("Высота", "Height"), "barH", 60, 220, 130)
                slider(t("Толщина штрихов, %", "Bar thickness, %"), "thick", 70, 130, 100)
                slider(t("Закругление краёв", "Corner radius"), "barRadius", 0, 32, 14)
            }
            "qr" -> {
                slider(t("Размер, %", "Size, %"), "qrW", 40, 100, 80)
                slider(t("Закругление краёв", "Corner radius"), "qrRadius", 0, 32, 14)
            }
        }
        if (page_ in listOf("mlist", "mgrid", "cover", "barcode", "qr")) { show(); body.addView(preview) }
    }

    private fun draw(code: String, format: String): Bitmap {
        val f = BarcodeFormat.valueOf(format)
        val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8").takeIf { isSquare(format) && code.any { it.code > 127 } }
        if (!isSquare(format) && format != "PDF_417") {
            val m = MultiFormatWriter().encode(code, f, 0, 1)
            val unit = 10
            val extra = unit * (prefs.getInt("thick", 100) - 100) / 100f
            val b = Bitmap.createBitmap(m.width * unit, 10, Bitmap.Config.RGB_565)
            b.eraseColor(Color.WHITE)
            val canvas = Canvas(b)
            val paint = Paint().apply { color = Color.BLACK }
            var x = 0
            while (x < m.width) {
                if (!m[x, 0]) { x++; continue }
                val start = x
                while (x < m.width && m[x, 0]) x++
                canvas.drawRect(start * unit - extra / 2, 0f, x * unit + extra / 2, 10f, paint)
            }
            return b
        }
        val m = MultiFormatWriter().encode(code, f, 800, if (isSquare(format)) 800 else 300, hints)
        val pad = 32
        val b = Bitmap.createBitmap(m.width + pad * 2, m.height + pad * 2, Bitmap.Config.RGB_565)
        b.eraseColor(Color.WHITE)
        for (x in 0 until m.width) for (y in 0 until m.height) if (m[x, y]) b.setPixel(x + pad, y + pad, Color.BLACK)
        return b
    }

    private fun newCard(code: String, format: String) = startEdit(Card(JSONObject()).also {
        it["id"] = UUID.randomUUID().toString(); it["code"] = code; it["format"] = if (format in formats) format else "CODE_128"
        it["format2"] = "QR_CODE"; it["color"] = colors[0]
    })
    private fun startEdit(c: Card) { editFrom = screen; draft = Card(JSONObject(c.o.toString())); screen = "edit"; render() }

    private fun edit(d: Card, body: LinearLayout, title: (String) -> Unit) {
        title(t("Карта", "Card"))
        fun field(key: String, hint: String) = body.addView(EditText(this).apply {
            setText(d[key]); this.hint = hint
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable) { d[key] = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        field("name", t("Название", "Name"))
        for (n in listOf("", "2")) {
            field("code$n", t("Номер / содержимое кода ", "Number / code content ") + n)
            body.addView(button(t("Формат: ", "Format: ") + d["format$n"]) {
                choose(t("Формат", "Format"), formats) { d["format$n"] = formats[it]; render() }
            })
        }
        body.addView(button(t("Цвет карты", "Card color")) {
            val names = t("Синий,Красный,Зелёный,Фиолетовый,Оранжевый,Бирюзовый,Розовый,Серый", "Blue,Red,Green,Purple,Orange,Teal,Pink,Gray").split(",") + t("Свой цвет", "Custom color")
            choose(t("Цвет", "Color"), names) {
                if (it < colors.size) { d["color"] = colors[it]; render() }
                else pickColor(t("Цвет", "Color"), cardColor(d["color"])) { color ->
                    d["color"] = if (color == null) colors[0] else String.format("#%06X", color and 0xFFFFFF); render()
                }
            }
        }.apply { setTextColor(Color.WHITE); backgroundTintList = null; setBackgroundColor(cardColor(d["color"])); setTextColor(Color.WHITE) })
        listOf("cover" to t("Обложка", "Cover"), "front" to t("Фото спереди", "Front photo"), "back" to t("Фото сзади", "Back photo")).forEach { (key, label) ->
            body.addView(button(label + if (d[key].isEmpty()) " +" else " ✓") {
                val items = mutableListOf(t("Выбрать фото", "Choose photo"))
                if (d[key].isNotEmpty()) items.add(t("Убрать", "Remove"))
                choose(label, items) { if (it == 0) { photoKey = key; picker.launch("image/*") } else { d[key] = ""; render() } }
            })
        }
        body.addView(button(t("Сохранить", "Save")) {
            if (d["name"].isBlank()) return@button toast(t("Введите название", "Enter a name"))
            for (n in listOf("", "2")) if (d["code$n"].isNotEmpty() && runCatching { draw(d["code$n"], d["format$n"]) }.isFailure)
                return@button toast(t("Номер не подходит для формата ", "Number does not fit format ") + d["format$n"])
            val i = cards.indexOfFirst { it["id"] == d["id"] }
            if (i < 0) cards.add(d) else cards[i] = d
            persist(); cleanup(); screen = editFrom; render()
        })
    }

    private fun delete(list: List<Card>) {
        AlertDialog.Builder(this).setMessage(t("Удалить?", "Delete?") + " " + list.joinToString { it["name"] })
            .setNegativeButton(t("Отмена", "Cancel"), null)
            .setPositiveButton(t("Удалить", "Delete")) { _, _ ->
                cards.removeAll(list); selected.clear(); persist(); cleanup(); screen = "list"; render()
            }.show()
    }
    private fun cleanup() {
        val used = cards.flatMap { listOf(it["cover"], it["front"], it["back"]) }
        filesDir.listFiles()?.filter { it.name.endsWith(".jpg") && it.name !in used && it.name != prefs.getString("bgImage", "") }?.forEach { it.delete() }
    }

    private fun load(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1600))
    }

    private fun decode(src: Bitmap) {
        toast(t("Ищу код…", "Searching for a code…"))
        Thread {
            val r = runCatching { search(src) }.getOrNull()
            runOnUiThread {
                if (r != null) newCard(r.text, r.barcodeFormat.name)
                else toast(t("Код на фото не найден", "No code found in photo"))
            }
        }.start()
    }

    private fun search(src: Bitmap): com.google.zxing.Result? {
        val reader = MultiFormatReader()
        val hints = mapOf(DecodeHintType.TRY_HARDER to true)
        for (part in listOf(1f, 0.7f, 0.45f)) {
            val w = (src.width * part).toInt()
            val h = (src.height * part).toInt()
            for (size in listOf(1000, 1600, 600)) {
                val k = minOf(2f, size.toFloat() / maxOf(w, h))
                for (angle in listOf(0f, 90f, 45f, 135f)) {
                    val m = Matrix().apply { postScale(k, k); postRotate(angle) }
                    val b = Bitmap.createBitmap(src, (src.width - w) / 2, (src.height - h) / 2, w, h, m, true)
                    val px = IntArray(b.width * b.height)
                    b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                    val source = RGBLuminanceSource(b.width, b.height, px)
                    for (light in listOf(source, source.invert()))
                        for (binarizer in listOf(HybridBinarizer(light), GlobalHistogramBinarizer(light))) {
                            val found = runCatching { reader.decode(BinaryBitmap(binarizer), hints) }.getOrNull()
                            if (found != null) return found
                        }
                }
            }
        }
        return null
    }
}
