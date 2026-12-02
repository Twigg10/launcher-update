package dev.tablauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.CalendarContract
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Palette */
object C {
    val FG = Color.parseColor("#D7DAE0")
    val BRIGHT = Color.parseColor("#F2F3F5")
    val DIM = Color.parseColor("#8B929C")
    val FAINT = Color.parseColor("#5E646D")
    val ERR = Color.parseColor("#FF8A8A")
    val ACCENT = Color.parseColor(Config.ACCENT)
}

/** Append coloured text */
fun SpannableStringBuilder.c(text: String, color: Int): SpannableStringBuilder {
    val start = length
    append(text)
    setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return this
}

class MainActivity : Activity() {

    data class App(val label: String, val pkg: String, val cls: String)

    private val io = Executors.newFixedThreadPool(3)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    // views
    private lateinit var top: LinearLayout
    private lateinit var leftCol: LinearLayout
    private lateinit var rightCol: LinearLayout
    private lateinit var face: WebView
    private lateinit var assistTitle: TextView
    private lateinit var assistSub: TextView
    private lateinit var terminal: View
    private lateinit var results: ListView
    private lateinit var termScroll: ScrollView
    private lateinit var termText: TextView
    private lateinit var tabTermux: TextView
    private lateinit var tabClaude: TextView
    private lateinit var cwdText: TextView
    private lateinit var input: EditText
    private lateinit var favRow: LinearLayout
    private lateinit var dateText: TextView
    private lateinit var ghText: TextView
    private lateinit var sysText: TextView
    private lateinit var envText: TextView

    // state
    private var apps: List<App> = emptyList()
    private val adapter = ResultAdapter()
    private val termLog = SpannableStringBuilder()
    private val claudeLog = SpannableStringBuilder()
    private var showingClaude = false
    private var cwd = Termux.HOME
    private var cmdId = 1000
    private val pendingCmds = HashMap<Int, Pair<String, Boolean>>() // id -> (command, isCd)
    private var waitingForPermission: String? = null
    private val history = ArrayList<Claude.Msg>()
    private var claudeBusy = false
    private var lastFeedsAt = 0L
    private var weatherLine = "…"
    private var rateLine = "…"
    private var tts: TextToSpeech? = null
    private var ttsLangOk = false

    private val ticker = object : Runnable {
        override fun run() {
            refreshLocal()
            ui.postDelayed(this, 30_000L)
        }
    }

    private val termuxReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onTermuxResult(intent)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("launcher", Context.MODE_PRIVATE)
        cwd = prefs.getString("cwd", Termux.HOME) ?: Termux.HOME

        top = findViewById(R.id.top)
        leftCol = findViewById(R.id.leftCol)
        rightCol = findViewById(R.id.rightCol)
        face = findViewById(R.id.face)
        assistTitle = findViewById(R.id.assistTitle)
        assistSub = findViewById(R.id.assistSub)
        terminal = findViewById(R.id.terminal)
        results = findViewById(R.id.results)
        termScroll = findViewById(R.id.termScroll)
        termText = findViewById(R.id.termText)
        tabTermux = findViewById(R.id.tabTermux)
        tabClaude = findViewById(R.id.tabClaude)
        cwdText = findViewById(R.id.cwdText)
        input = findViewById(R.id.input)
        favRow = findViewById(R.id.favRow)
        dateText = findViewById(R.id.dateText)
        ghText = findViewById(R.id.ghText)
        sysText = findViewById(R.id.sysText)
        envText = findViewById(R.id.envText)

        findViewById<TextView>(R.id.promptGlyph).setTextColor(C.ACCENT)

        // animated face
        face.setBackgroundColor(Color.TRANSPARENT)
        face.settings.javaScriptEnabled = true
        face.isVerticalScrollBarEnabled = false
        face.isHorizontalScrollBarEnabled = false
        face.setOnTouchListener { _, _ -> true }
        face.loadUrl("file:///android_asset/face.html")
        if (prefs.getBoolean("lowPower", false)) {
            face.postDelayed({ face.evaluateJavascript("setLow(true)", null) }, 800)
        }

        // tabs
        tabTermux.setOnClickListener { showTab(claude = false) }
        tabClaude.setOnClickListener { showTab(claude = true) }
        termText.setOnLongClickListener {
            if (showingClaude) {
                claudeLog.clear()
                history.clear()
            } else {
                termLog.clear()
            }
            renderLog()
            toast("გასუფთავდა")
            true
        }

        // assistant
        findViewById<ImageView>(R.id.micBtn).setOnClickListener { startVoice() }
        findViewById<View>(R.id.assistBar).setOnLongClickListener {
            openSettings()
            true
        }

        // input
        results.adapter = adapter
        results.setOnItemClickListener { _, _, pos, _ -> launch(adapter.items[pos]) }
        results.setOnItemLongClickListener { _, _, pos, _ ->
            toggleFavorite(adapter.items[pos].pkg)
            true
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onInputChanged(s?.toString().orEmpty())
            }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                submit(input.text.toString())
                true
            } else {
                false
            }
        }

        // cards
        findViewById<View>(R.id.cardGh).setOnClickListener {
            val user = prefs.getString("ghUser", "").orEmpty()
            if (user.isBlank()) openSettings() else refreshFeeds(force = true)
        }
        findViewById<View>(R.id.cardSys).setOnClickListener {
            safeStart(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
        findViewById<View>(R.id.cardEnv).setOnClickListener { refreshFeeds(force = true) }

        // termux results
        val filter = IntentFilter(Termux.ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(termuxReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(termuxReceiver, filter)
        }

        // text to speech (used only if the language is available)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale.forLanguageTag("ka-GE")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                ttsLangOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { ui.post { setFace("talk") } }
                    override fun onDone(utteranceId: String?) { ui.post { setFace("idle") } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { ui.post { setFace("idle") } }
                })
            }
        }

        applyOrientation()
        welcome()
        showTab(claude = false)

        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("askedCalendar", false)
        ) {
            prefs.edit().putBoolean("askedCalendar", true).apply()
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
        }
    }

    override fun onResume() {
        super.onResume()
        face.onResume()
        clearInput()
        loadApps()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
        refreshFeeds(force = false)
    }

    override fun onPause() {
        super.onPause()
        face.onPause()
        ui.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(termuxReceiver)
        } catch (e: Exception) {
            // already unregistered
        }
        tts?.shutdown()
        face.destroy()
        io.shutdownNow()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (input.text.isNotEmpty()) clearInput()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_CALENDAR -> refreshLocal()
            REQ_TERMUX -> {
                val cmd = waitingForPermission
                waitingForPermission = null
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    if (cmd != null) runShell(cmd)
                } else {
                    logTerm(SpannableStringBuilder().c(
                        "Termux-ის ნებართვა არ არის. Settings → Apps → Dev Launcher → Permissions → " +
                            "„Run commands in Termux environment\"\n", C.ERR))
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (resultCode == RESULT_OK && !text.isNullOrBlank()) {
                askClaude(text)
            } else {
                setAssistant("ready", "")
                setFace("idle")
            }
        }
    }

    // ------------------------------------------------------------------ layout

    private fun applyOrientation() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        top.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        leftCol.layoutParams = if (land) LinearLayout.LayoutParams(0, match, 0.36f)
        else LinearLayout.LayoutParams(match, 0, 0.42f)
        val rp = if (land) LinearLayout.LayoutParams(0, match, 0.64f)
        else LinearLayout.LayoutParams(match, 0, 0.58f)
        if (land) rp.marginStart = dp(24) else rp.topMargin = dp(16)
        rightCol.layoutParams = rp
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    // ------------------------------------------------------------------ input routing

    private fun onInputChanged(text: String) {
        val t = text.trim()
        if (t.isEmpty() || t.startsWith("$") || t.startsWith("?") || t.startsWith(":")) {
            results.visibility = View.GONE
            terminal.visibility = View.VISIBLE
            adapter.update(emptyList())
            return
        }
        val q = t.lowercase(Locale.ROOT)
        adapter.update(apps.filter { it.label.lowercase(Locale.ROOT).contains(q) || it.pkg.contains(q) })
        terminal.visibility = View.GONE
        results.visibility = View.VISIBLE
    }

    private fun submit(raw: String) {
        val t = raw.trim()
        if (t.isEmpty()) return
        when {
            t.startsWith("$") -> {
                clearInput()
                runShell(t.removePrefix("$").trim())
            }
            t.startsWith("?") -> {
                clearInput()
                askClaude(t.removePrefix("?").trim())
            }
            t.startsWith(":") -> {
                clearInput()
                command(t.removePrefix(":").trim().lowercase(Locale.ROOT))
            }
            else -> adapter.items.firstOrNull()?.let { launch(it) }
        }
    }

    private fun command(c: String) {
        when (c) {
            "config", "settings" -> openSettings()
            "clear" -> {
                termLog.clear(); claudeLog.clear(); history.clear(); renderLog()
            }
            "apps" -> showAllApps()
            "help" -> welcome()
            else -> logTerm(SpannableStringBuilder().c("უცნობი ბრძანება :$c  (:help)\n", C.ERR))
        }
    }

    private fun clearInput() {
        if (input.text.isNotEmpty()) input.setText("")
        input.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun showAllApps() {
        adapter.update(apps)
        terminal.visibility = View.GONE
        results.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ terminal / logs

    private fun welcome() {
        termLog.c("Dev Studio ${Config.VERSION}\n", C.BRIGHT)
            .c("  აპის სახელი   ", C.DIM).c("გახსნა (ხანგრძლივი შეხება = დამაგრება)\n", C.FG)
            .c("  \$ ბრძანება   ", C.DIM).c("Termux-ში გაშვება\n", C.FG)
            .c("  ? კითხვა      ", C.DIM).c("Claude-ის კითხვა (ან მიკროფონი)\n", C.FG)
            .c("  :config       ", C.DIM).c("პარამეტრები (API გასაღები, GitHub)\n", C.FG)
            .c("  :apps :clear  ", C.DIM).c("ყველა აპი · გასუფთავება\n\n", C.FG)
        renderLog()
    }

    private fun showTab(claude: Boolean) {
        showingClaude = claude
        tabClaude.setBackgroundResource(if (claude) R.drawable.tab_active else 0)
        tabTermux.setBackgroundResource(if (claude) 0 else R.drawable.tab_active)
        tabClaude.setTextColor(if (claude) C.BRIGHT else C.DIM)
        tabTermux.setTextColor(if (claude) C.DIM else C.BRIGHT)
        cwdText.text = if (claude) prefs.getString("model", Config.CLAUDE_MODEL) else Termux.prettyPath(cwd)
        renderLog()
    }

    private fun renderLog() {
        trim(termLog)
        trim(claudeLog)
        termText.text = SpannableStringBuilder(if (showingClaude) claudeLog else termLog)
        termScroll.post { termScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun trim(sb: SpannableStringBuilder) {
        val max = 20_000
        if (sb.length > max) sb.delete(0, sb.length - max)
    }

    private fun logTerm(s: CharSequence) {
        termLog.append(s)
        if (showingClaude) showTab(claude = false) else renderLog()
    }

    private fun logClaude(s: CharSequence) {
        claudeLog.append(s)
        if (!showingClaude) showTab(claude = true) else renderLog()
    }

    // ------------------------------------------------------------------ termux

    private fun runShell(cmd: String) {
        if (cmd.isEmpty()) return
        val prompt = SpannableStringBuilder().c("${Termux.prettyPath(cwd)} $ ", C.DIM).c("$cmd\n", C.BRIGHT)
        if (!Termux.isInstalled(this)) {
            logTerm(prompt.c("Termux დაყენებული არ არის (F-Droid ან GitHub).\n", C.ERR))
            return
        }
        if (checkSelfPermission(Termux.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            waitingForPermission = cmd
            requestPermissions(arrayOf(Termux.PERMISSION), REQ_TERMUX)
            return
        }
        logTerm(prompt)

        val isCd = cmd == "cd" || cmd.startsWith("cd ")
        val script = if (isCd) {
            val target = cmd.removePrefix("cd").trim().ifEmpty { "~" }
            "cd ${Termux.quote(cwd)} && cd $target && pwd"
        } else {
            "cd ${Termux.quote(cwd)} 2>/dev/null || cd ~; $cmd"
        }
        val id = cmdId++
        pendingCmds[id] = cmd to isCd
        try {
            Termux.run(this, script, id)
        } catch (e: Exception) {
            pendingCmds.remove(id)
            logTerm(SpannableStringBuilder().c("ვერ გაეშვა: ${e.message}\n", C.ERR))
        }
    }

    private fun onTermuxResult(intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        val (_, isCd) = pendingCmds.remove(id) ?: ("" to false)
        val b = intent.getBundleExtra(Termux.RESULT_BUNDLE)
        if (b == null) {
            logTerm(SpannableStringBuilder().c("Termux-მა პასუხი არ დააბრუნა\n", C.ERR))
            return
        }
        val out = b.getString(Termux.STDOUT).orEmpty()
        val err = b.getString(Termux.STDERR).orEmpty()
        val code = b.getInt(Termux.EXIT_CODE, 0)
        val errMsg = b.getString(Termux.ERRMSG)
        val sb = SpannableStringBuilder()

        if (!errMsg.isNullOrBlank()) {
            sb.c(errMsg.trim() + "\n", C.ERR)
            if (errMsg.contains("allow-external-apps")) {
                sb.c("Termux-ში გაუშვით:\n", C.DIM)
                    .c("echo \"allow-external-apps=true\" >> ~/.termux/termux.properties\n", C.FG)
            }
        }
        if (isCd && code == 0 && out.isNotBlank()) {
            cwd = out.trim().lines().last()
            prefs.edit().putString("cwd", cwd).apply()
            cwdText.text = Termux.prettyPath(cwd)
        } else if (out.isNotEmpty()) {
            sb.c(out.take(8000).trimEnd() + "\n", C.FG)
        }
        if (err.isNotEmpty()) sb.c(err.take(4000).trimEnd() + "\n", C.ERR)
        if (code != 0) sb.c("[exit $code]\n", C.FAINT)
        logTerm(sb)
    }

    // ------------------------------------------------------------------ claude

    private fun askClaude(question: String) {
        if (question.isEmpty() || claudeBusy) return
        val key = prefs.getString("apiKey", "").orEmpty()
        logClaude(SpannableStringBuilder().c("you › ", C.DIM).c("$question\n", C.BRIGHT))
        if (key.isBlank()) {
            logClaude(SpannableStringBuilder().c(
                "API გასაღები არ არის. ჩაწერეთ :config ან ხანგრძლივად შეეხეთ ასისტენტის ზოლს.\n\n", C.ERR))
            return
        }
        claudeBusy = true
        setFace("think")
        setAssistant("thinking", "„$question\"")
        history.add(Claude.Msg("user", question))
        while (history.size > 12) history.removeAt(0)
        val snapshot = ArrayList(history)
        val model = prefs.getString("model", Config.CLAUDE_MODEL).orEmpty().ifBlank { Config.CLAUDE_MODEL }

        io.execute {
            val result = try {
                Result.success(Claude.ask(key, model, snapshot))
            } catch (e: Exception) {
                Result.failure(e)
            }
            ui.post {
                claudeBusy = false
                result.onSuccess { answer ->
                    history.add(Claude.Msg("assistant", answer))
                    logClaude(SpannableStringBuilder().c("claude › ", C.ACCENT).c("$answer\n\n", C.FG))
                    setAssistant("ready", answer)
                    speak(answer)
                }.onFailure { e ->
                    if (history.isNotEmpty()) history.removeAt(history.size - 1)
                    logClaude(SpannableStringBuilder().c("შეცდომა: ${e.message}\n\n", C.ERR))
                    setAssistant("error", e.message.orEmpty())
                    setFace("idle")
                }
            }
        }
    }

    private fun speak(text: String) {
        val t = tts
        val georgian = text.any { it in 'Ⴀ'..'ჿ' }
        if (t != null && ttsLangOk && prefs.getBoolean("speak", true)) {
            t.setLanguage(if (georgian) Locale.forLanguageTag("ka-GE") else Locale.US)
            t.speak(text.take(400), TextToSpeech.QUEUE_FLUSH, null, "ans")
        } else {
            setFace("talk")
            ui.postDelayed({ setFace("idle") }, 2500)
        }
    }

    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Config.SPEECH_LANG)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "რით დაგეხმაროთ?")
        try {
            setFace("listen")
            setAssistant("listening", "")
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_VOICE)
        } catch (e: Exception) {
            setFace("idle")
            setAssistant("ready", "")
            toast("ხმის ამოცნობა მიუწვდომელია (Google app)")
        }
    }

    private fun setAssistant(state: String, sub: String) {
        assistTitle.text = "claude · $state"
        assistSub.text = sub
    }

    private fun setFace(state: String) {
        face.evaluateJavascript("setState('$state')", null)
    }

    // ------------------------------------------------------------------ settings

    private fun openSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(label: String, key: String, def: String, secret: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(C.DIM)
                setPadding(0, dp(12), 0, 0)
            })
            val e = EditText(this).apply {
                setText(prefs.getString(key, def))
                setSingleLine(true)
                typeface = Typeface.MONOSPACE
                textSize = 14f
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            box.addView(e)
            return e
        }
        val apiKey = field("Claude API გასაღები", "apiKey", "", secret = true)
        val model = field("Claude მოდელი", "model", Config.CLAUDE_MODEL)
        val ghUser = field("GitHub მომხმარებელი", "ghUser", "")
        val ghToken = field("GitHub token (არასავალდებულო)", "ghToken", "", secret = true)
        val city = field("ქალაქი", "city", Config.CITY)
        val lat = field("განედი (lat)", "lat", Config.LAT.toString())
        val lon = field("გრძედი (lon)", "lon", Config.LON.toString())
        val speakBox = android.widget.CheckBox(this).apply {
            text = "პასუხის ხმამაღლა წაკითხვა (თუ ენა ხელმისაწვდომია)"
            isChecked = prefs.getBoolean("speak", true)
        }
        val lowBox = android.widget.CheckBox(this).apply {
            text = "ენერგიის დაზოგვა (სახის მსუბუქი ანიმაცია)"
            isChecked = prefs.getBoolean("lowPower", false)
        }
        box.addView(speakBox)
        box.addView(lowBox)

        AlertDialog.Builder(this, R.style.Theme_DevLauncher_Dialog)
            .setTitle("Dev Studio · პარამეტრები")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("შენახვა") { _, _ ->
                prefs.edit()
                    .putString("apiKey", apiKey.text.toString().trim())
                    .putString("model", model.text.toString().trim().ifBlank { Config.CLAUDE_MODEL })
                    .putString("ghUser", ghUser.text.toString().trim())
                    .putString("ghToken", ghToken.text.toString().trim())
                    .putString("city", city.text.toString().trim().ifBlank { Config.CITY })
                    .putString("lat", lat.text.toString().trim())
                    .putString("lon", lon.text.toString().trim())
                    .putBoolean("speak", speakBox.isChecked)
                    .putBoolean("lowPower", lowBox.isChecked)
                    .apply()
                if (lowBox.isChecked) face.evaluateJavascript("setLow(true)", null) else face.reload()
                refreshFeeds(force = true)
                if (showingClaude) showTab(claude = true)
                toast("შენახულია")
            }
            .setNegativeButton("გაუქმება", null)
            .show()
    }

    // ------------------------------------------------------------------ apps & favourites

    private fun loadApps() {
        io.execute {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val list = pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
                .sortedBy { it.label.lowercase(Locale.ROOT) }
            ui.post {
                apps = list
                renderFavorites()
            }
        }
    }

    private fun launch(app: App) {
        val i = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.pkg, app.cls)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (!safeStart(i)) toast("ვერ გაიხსნა: ${app.label}")
    }

    private fun safeStart(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun favorites(): MutableList<String> {
        val saved = prefs.getString("favs2", null)
        if (saved != null) return saved.split(",").filter { it.isNotBlank() }.toMutableList()
        val installed = apps.map { it.pkg }.toSet()
        return Config.DEFAULT_FAVORITES.filter { it in installed }
            .distinctBy { Config.SHORT_NAMES[it] ?: it }
            .take(MAX_FAVS).toMutableList()
    }

    private fun toggleFavorite(pkg: String) {
        val f = favorites()
        when {
            pkg in f -> { f.remove(pkg); toast("ამოღებულია") }
            f.size >= MAX_FAVS -> { toast("მაქსიმუმ $MAX_FAVS. ჯერ ერთი ამოიღეთ"); return }
            else -> { f.add(pkg); toast("დამაგრებულია") }
        }
        prefs.edit().putString("favs2", f.joinToString(",")).apply()
        renderFavorites()
    }

    private fun renderFavorites() {
        favRow.removeAllViews()
        val byPkg = apps.associateBy { it.pkg }
        favorites().mapNotNull { byPkg[it] }.forEach { app ->
            favRow.addView(favButton(
                Config.SHORT_NAMES[app.pkg] ?: app.label.lowercase(Locale.ROOT),
                app.label,
                { launch(app) },
                { toggleFavorite(app.pkg) },
            ))
        }
        favRow.addView(favButton("apps", "ყველა აპი", { showAllApps() }, null))
    }

    private fun favButton(text: String, desc: String, click: () -> Unit, longClick: (() -> Unit)?): TextView {
        return TextView(this).apply {
            this.text = text
            contentDescription = desc
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextColor(C.FG)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundResource(R.drawable.btn_outline)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { click() }
            if (longClick != null) setOnLongClickListener { longClick(); true }
            layoutParams = LinearLayout.LayoutParams(dp(82), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(10)
            }
        }
    }

    // ------------------------------------------------------------------ cards

    /** Things that need no network: date, sys, next event. */
    private fun refreshLocal() {
        val ka = Locale.forLanguageTag("ka")
        dateText.text = SimpleDateFormat("EEE, d MMMM", ka).format(Date())

        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val bat = if (level >= 0 && scale > 0) level * 100 / scale else 0

        val mi = ActivityManager.MemoryInfo()
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val ram = if (mi.totalMem > 0) ((mi.totalMem - mi.availMem) * 100 / mi.totalMem).toInt() else 0

        val st = StatFs(Environment.getDataDirectory().path)
        val disk = if (st.totalBytes > 0) ((st.totalBytes - st.availableBytes) * 100 / st.totalBytes).toInt() else 0

        sysText.text = SpannableStringBuilder()
            .append(bar("bat ", bat)).append("\n")
            .append(bar("ram ", ram)).append("\n")
            .append(bar("disk", disk))

        refreshNextEvent()
    }

    private fun bar(label: String, pct: Int): CharSequence {
        val n = (pct.coerceIn(0, 100) + 5) / 10
        return SpannableStringBuilder()
            .c("$label ", C.DIM)
            .c("█".repeat(n), C.FG)
            .c("░".repeat(10 - n), C.FAINT)
            .c(" ${pct}%", C.BRIGHT)
    }

    private var nextEventLine = ""

    private fun refreshNextEvent() {
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            nextEventLine = ""
            renderEnv()
            return
        }
        io.execute {
            val now = System.currentTimeMillis()
            val end = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
            }.timeInMillis
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, end)
            var line = "—"
            try {
                contentResolver.query(
                    builder.build(),
                    arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                        CalendarContract.Instances.ALL_DAY),
                    "${CalendarContract.Instances.ALL_DAY} = 0", null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val t = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(c.getLong(1)))
                        line = "$t ${c.getString(0) ?: ""}"
                    }
                }
            } catch (e: Exception) {
                // ignore
            }
            ui.post {
                nextEventLine = line
                renderEnv()
            }
        }
    }

    private fun renderEnv() {
        envText.text = SpannableStringBuilder()
            .c(prefs.getString("city", Config.CITY).orEmpty() + " ", C.DIM).c(weatherLine + "\n", C.BRIGHT)
            .c("usd/gel ", C.DIM).c(rateLine + "\n", C.BRIGHT)
            .c("next ", C.DIM).c(nextEventLine.ifEmpty { "—" }, C.FG)
    }

    /** Weather, exchange rate and GitHub (every 30 min, or on tap). */
    private fun refreshFeeds(force: Boolean) {
        if (!force && System.currentTimeMillis() - lastFeedsAt < 30 * 60 * 1000L) return
        lastFeedsAt = System.currentTimeMillis()
        val lat = prefs.getString("lat", null)?.toDoubleOrNull() ?: Config.LAT
        val lon = prefs.getString("lon", null)?.toDoubleOrNull() ?: Config.LON
        val user = prefs.getString("ghUser", "").orEmpty()
        val token = prefs.getString("ghToken", "")

        io.execute {
            val w = try {
                Feeds.weather(lat, lon).let { "${it.temp}° ${it.sky}" }
            } catch (e: Exception) {
                "offline"
            }
            val r = try {
                String.format(Locale.ROOT, "%.4f", Feeds.usdGel())
            } catch (e: Exception) {
                "n/a"
            }
            ui.post {
                weatherLine = w
                rateLine = r
                renderEnv()
            }
        }

        if (user.isBlank()) {
            ghText.text = SpannableStringBuilder()
                .c("GitHub არ არის\n", C.DIM).c(":config ", C.ACCENT).c("დასაკავშირებლად", C.DIM)
            return
        }
        io.execute {
            val sb = SpannableStringBuilder()
            try {
                val g = Feeds.github(user, token)
                sb.c("${g.openPrs} ", C.BRIGHT).c("open PRs\n", C.DIM)
                    .c("${g.commitsToday} ", C.BRIGHT).c("commits today\n", C.DIM)
                    .c(g.lastRepo?.substringAfter('/') ?: user, C.FG)
            } catch (e: Exception) {
                sb.c("GitHub: ${e.message}", C.ERR)
            }
            ui.post { ghText.text = sb }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ search results

    inner class ResultAdapter : BaseAdapter() {
        var items: List<App> = emptyList()
            private set

        fun update(list: List<App>) {
            items = list
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView ?: layoutInflater.inflate(R.layout.item_app, parent, false)) as TextView
            val a = items[position]
            tv.text = SpannableStringBuilder()
                .c("> ", C.ACCENT)
                .c(a.label, C.FG)
                .c("   ${a.pkg}", C.FAINT)
            return tv
        }
    }

    companion object {
        private const val REQ_CALENDAR = 1
        private const val REQ_TERMUX = 2
        private const val REQ_VOICE = 3
        private const val MAX_FAVS = 5
    }
}
