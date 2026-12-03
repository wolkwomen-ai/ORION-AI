package uz.arion.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.io.File
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var page: LinearLayout
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var micButton: TextView
    private lateinit var sendButton: TextView
    private lateinit var voiceButton: TextView
    private lateinit var plusButton: TextView
    private var recognizer: SpeechRecognizer? = null
    private var localTts: TextToSpeech? = null
    @Volatile private var localTtsReady = false
    private var listening = false
    private var liveMode = false
    private var voicePanel: View? = null
    private var collapsedVoiceView: View? = null
    private var orb: OrbView? = null
    private var lastRms = 0f
    private var waitingForAnswer = false
    private var pendingVoiceMode = false
    private var voicePaused = false
    private var agentMode = false
    private val agentCore = ArionAgentCore()
    private val arionBpeNeuralCore by lazy { ArionBpeNeuralCore(File(filesDir, "arion_neural/arion-phone-bpe.arn"), File(filesDir, "arion_neural/arion-tokenizer.bpe")) }
    private val arionTrainingCorpus by lazy { ArionTrainingCorpus(File(filesDir, "arion_neural/training")) }
    private val ggufModelStore by lazy { ArionGgufModelStore(this) }
    private val ggufPickerRequestCode = 710
    private var agentLedgerLoaded = false
    private var pendingTxtContent = ""
    private var pendingTxtName = "arion_eslatma.txt"
    private var liveTranscriptView: TextView? = null
    private val chatHistory = mutableListOf<JSONObject>()

    private fun startLocalServerService(action: String = ArionLocalServerService.ACTION_START) {
        val serviceIntent = Intent(this, ArionLocalServerService::class.java).setAction(action)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Mahalliy serverni ishga tushirib bo‘lmadi: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun isLocalServerServiceRunning(): Boolean =
        getSharedPreferences("arion_local_service", Context.MODE_PRIVATE)
            .getBoolean("running", false)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge: kontentni status/nav paneli va klaviaturadan aniq inset bilan ajratamiz.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        buildScreen()
        startLocalServerService()
        initLocalSpeech()
        thread(name = "arion-gguf-autoload") {
            val model = ggufModelStore.modelFile
            if (model.isFile) runCatching { ArionLlamaEngine.load(model.absolutePath, 2, 1024) }
                .onSuccess { runOnUiThread { status.text = "Mahalliy GGUF modeli tayyor" } }
                .onFailure { runOnUiThread { status.text = "GGUF model yuklanmadi: ${it.message}" } }
        }
        addMessage("ARION", "Assalomu alaykum! Men ARIONman. Telefon ichidagi mustaqil server ishga tushirildi.")
    }

    private fun buildScreen() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(76)
        }
        val menu = actionText("☰", Color.WHITE, Color.rgb(35,35,35), 24) { openDrawer() }
        header.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)))
        val headerOrb = OrbView(this)
        orb = headerOrb
        header.addView(headerOrb, LinearLayout.LayoutParams(dp(68), dp(68)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        titleBox.addView(TextView(this).apply {
            text = "ARION"; textSize = 19f; setTextColor(Color.rgb(30,30,30)); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        titleBox.addView(TextView(this).apply {
            text = "AI yordamchi"; textSize = 11f; setTextColor(Color.GRAY); gravity = Gravity.CENTER
        })
        header.addView(titleBox, LinearLayout.LayoutParams(0, -2, 1f))
        val memoryButton = actionText("◉", Color.WHITE, Color.rgb(16,163,127), 23) { openMemory() }
        header.addView(memoryButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        page.addView(header)

        scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(Color.WHITE)
        }
        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(2), dp(12), dp(2), dp(16))
        }
        scroll.addView(chat)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        status = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
        }
        page.addView(status, LinearLayout.LayoutParams(-1, dp(18)))

        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = rounded(Color.rgb(247,247,248), 28)
            background = rounded(Color.rgb(247,247,248), 28).apply {
                setStroke(dp(1), Color.rgb(225,225,225))
            }
            elevation = dp(1).toFloat()
        }
        plusButton = actionText("+", Color.rgb(235,235,235), Color.rgb(35,35,35), 27) {
            Toast.makeText(this, "Qo‘shimcha imkoniyatlar keyingi bosqichda ulanadi", Toast.LENGTH_SHORT).show()
        }
        composer.addView(plusButton, LinearLayout.LayoutParams(dp(40), dp(40)))

        input = EditText(this).apply {
            hint = "Xabar yozing"
            textSize = 16f
            minLines = 1
            maxLines = 5
            setTextColor(Color.rgb(30,30,30))
            setHintTextColor(Color.GRAY)
            setPadding(dp(10), dp(8), dp(6), dp(8))
            background = null
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { sendMessage(); true } else false
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && liveMode) {
                    voicePaused = true
                    listening = false
                    try { recognizer?.cancel() } catch (_: Exception) {}
                    micButton.text = "🎙"
                    micButton.contentDescription = "Ovozli tinglashni davom ettirish"
                    status.text = "Matn yozishingiz mumkin"
                }
            }
        }
        composer.addView(input, LinearLayout.LayoutParams(0, -2, 1f))

        micButton = actionText("🎙", Color.TRANSPARENT, Color.rgb(20,20,20), 19) { startDictation() }
        composer.addView(micButton, LinearLayout.LayoutParams(dp(40), dp(40)))

        sendButton = actionText("≋", Color.rgb(37,99,235), Color.WHITE, 23) {
            if (input.text.toString().trim().isNotEmpty()) sendMessage() else openVoiceMode()
        }
        composer.addView(sendButton, LinearLayout.LayoutParams(dp(42), dp(42)))

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                sendButton.text = if (hasText) "↑" else if (liveMode) "×" else "≋"
                sendButton.contentDescription = if (hasText) "Yuborish" else if (liveMode) "Ovozli suhbatni yopish" else "Ovozli suhbat"
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        val composerLp = LinearLayout.LayoutParams(-1, -2)
        composerLp.topMargin = dp(8)
        page.addView(composer, composerLp)

        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // Klaviatura ochilganda butun pastki yozish paneli uning ustiga ko‘tariladi.
        // Chat maydoni oq fonda qoladi; xabarlar klaviatura ortida berkinib ketmaydi.
        var imeWasVisible = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            view.setPadding(0, bars.top, 0, if (imeVisible) ime.bottom else bars.bottom)
            if (imeVisible && !imeWasVisible) {
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
            imeWasVisible = imeVisible
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    // ChatGPT uslubidagi chap yon menyu; mavjud ARION amallari saqlanadi.
    private fun openDrawer() {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { root.removeView(this) }
        }
        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(34), dp(14), dp(18))
            setBackgroundColor(Color.WHITE)
            elevation = dp(18).toFloat()
            setOnClickListener { }
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "ARION AI"
                textSize = 21f
                setTextColor(Color.rgb(25, 35, 55))
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@MainActivity).apply {
                text = "Shaxsiy sun’iy intellekt yordamchi"
                textSize = 11f
                setTextColor(Color.GRAY)
            })
        }
        heading.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(actionText("×", Color.rgb(245,246,248), Color.DKGRAY, 25) {
            root.removeView(scrim)
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        drawer.addView(heading)

        val newChat = TextView(this).apply {
            text = "＋   Yangi suhbat"
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(25, 35, 55))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(12), 0)
            background = rounded(Color.rgb(240,246,255), 16)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                root.removeView(scrim)
                this@MainActivity.newChat()
            }
        }
        drawer.addView(newChat, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(26)
            bottomMargin = dp(20)
        })

        val scrollMenu = ScrollView(this).apply { isFillViewport = true }
        val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun section(label: String) {
            items.addView(TextView(this).apply {
                text = label
                textSize = 11f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(130, 138, 150))
                setPadding(dp(8), dp(14), dp(8), dp(8))
            })
        }
        fun item(icon: String, label: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(8), 0)
                background = rounded(Color.WHITE, 12)
                isClickable = true
                isFocusable = true
            }
            row.addView(TextView(this).apply {
                text = icon
                textSize = 19f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(55, 65, 80))
            }, LinearLayout.LayoutParams(dp(34), dp(46)))
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.rgb(45, 50, 60))
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, -1, 1f))
            row.setOnClickListener {
                root.removeView(scrim)
                action()
            }
            items.addView(row, LinearLayout.LayoutParams(-1, dp(48)))
        }

        section("ISH VA SUHBAT")
        item("▧", "Rasm tanlash") { chooseImage() }
        item("◉", "Xotira") { openMemory() }
        item("🧠", "O‘zini rivojlantirish") { openSelfDevelopment() }
        item("✦", "Agent rejimi") { toggleAgentMode() }
        item("🧠", "Mustaqil agent markazi") { openAgentCenter() }
        item("🧠", "ARION telefon modeli") { openLocalModelManager() }
        item("⬇", "Katta oflayn GGUF modelini tanlash") { openGgufModelPicker() }
        item("💰", "Daromad imkoniyatlari") { openIncomeOpportunities() }
        item("🕶", "Maxfiy brend va biznes profili") { openPrivateBusinessProfile() }
        item("🔐", "VPN sozlamalari") { openVpnSettings() }
        section("QO‘SHIMCHA IMKONIYATLAR")
        item("☁", "Ob-havo") { openWeather() }
        item("▤", "TXT fayl yaratish") { createTxtFile() }
        item("⌕", "Mahalliy tadqiqot") { openInternetSearch() }
        item("⚙", "Telefon sozlamalari") { openPhoneSettings() }
        item("🎙", "Ovozli suhbat") { openVoiceMode() }
        scrollMenu.addView(items)
        drawer.addView(scrollMenu, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = TextView(this).apply {
            text = "ARION AI  •  5.1.1"
            textSize = 11f
            setTextColor(Color.GRAY)
            setPadding(dp(8), dp(14), dp(8), dp(4))
        }
        drawer.addView(footer)
        scrim.addView(drawer, FrameLayout.LayoutParams(dp(310), -1, Gravity.START))
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
    }

    private fun actionText(label: String, fill: Int, foreground: Int, size: Int, action: (View) -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = size.toFloat()
            gravity = Gravity.CENTER
            setTextColor(foreground)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
            isClickable = true
            isFocusable = true
            setOnClickListener { action(this) }
            contentDescription = label
        }
    }

    private fun addMessage(who: String, message: String) {
        val isUser = who == "Siz"
        val bubble = TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(Color.rgb(35,35,35))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextIsSelectable(true)
            if (isUser) {
                background = rounded(Color.rgb(240,240,240), 20)
            } else {
                background = null
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            addView(bubble, LinearLayout.LayoutParams(
                if (isUser) (resources.displayMetrics.widthPixels * 0.78f).toInt() else -1, -2
            ))
        }
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(2), dp(4), dp(2), dp(4))
        chat.addView(row, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun toggleAgentMode() {
        agentMode = !agentMode
        val message = if (agentMode) {
            "Mahalliy agent rejimi yoqildi. Bu tugma bulutli agentni ishga tushirmaydi."
        } else {
            "Mahalliy agent rejimi o'chirildi."
        }
        status.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }


    // Bulutli biznes paneli: mahsulotlar, vazifalar, haqiqiy tushum va ulanish holati.
    private fun openAgentCenter() {
        loadAgentLedgerOnce()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        panel.addView(TextView(this).apply {
            text = "ARION vazifalarni rejalashtiradi va daromad-xarajatlarni hisoblaydi. Xabar yuborish, buyurtmani tasdiqlash, pul o‘tkazish va real savdo hozircha avtomatik bajarilmaydi."
            textSize = 13f; setTextColor(Color.DKGRAY)
        })
        fun card(title: String, detail: String, click: () -> Unit) {
            val v = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(Color.rgb(246,248,251), 14); isClickable = true; isFocusable = true
            }
            v.addView(TextView(this).apply { text = title; textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(35,45,60)) })
            v.addView(TextView(this).apply { text = detail; textSize = 12f; setTextColor(Color.GRAY) })
            v.setOnClickListener { click() }
            panel.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        card("🚀  Daromad biznesini rejalash", "Brend nomi ostida xizmat yoki raqamli mahsulot loyihasini boshlash") { startIncomeBusinessPlan() }
        card("🕶  Maxfiy biznes profilini sozlash", "Ommaviy brend nomi va ish yo‘nalishini shifrlab saqlash") { openPrivateBusinessProfile() }
        card("＋  Yangi agent topshirig‘i", "Tadqiqot, xabar qoralamasi yoki buyurtma loyihasi") { showAgentTaskDialog() }
        card("📒  Daromad yoki xarajat kiritish", "Summalar telefonda saqlanadi") { showAgentLedgerDialog() }
        card("📊  Hisob-kitobni ko‘rish", "Jami daromad, xarajat va sof natija") { showAgentLedgerSummary() }
        card("📋  Joriy vazifalar", "Agent yadrosiga yuborilgan topshiriqlar") { showAgentTasks() }
        android.app.AlertDialog.Builder(this).setTitle("ARION — MUSTAQIL AGENT")
            .setView(ScrollView(this).apply { addView(panel) }).setNegativeButton("YOPISH", null).show()
    }


    private fun openPrivateBusinessProfile() {
        val vault = ArionPrivateStore(this)
        val saved = runCatching { JSONObject(vault.get("business_profile") ?: "{}") }.getOrElse { JSONObject() }
        val alias = EditText(this).apply {
            hint = "Ommaviy brend nomi (masalan: Sardor Digital)"
            setText(saved.optString("brand_alias"))
            setSingleLine(true)
        }
        val service = EditText(this).apply {
            hint = "Qanday xizmat yoki mahsulot taklif qilasiz?"
            setText(saved.optString("service"))
            minLines = 2
        }
        val skills = EditText(this).apply {
            hint = "Ko‘nikmalar (masalan: matn, tarjima, savdo, AI)"
            setText(saved.optString("skills"))
            minLines = 2
        }
        val hours = EditText(this).apply {
            hint = "Kuniga ajratiladigan vaqt (soat)"
            setText(saved.optString("hours_per_day"))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val budget = EditText(this).apply {
            hint = "Boshlang‘ich budjet (so‘m, 0 bo‘lsa bepul)"
            setText(saved.optString("budget_uzs"))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
            addView(TextView(this@MainActivity).apply {
                text = "Taxallus — ommaviy brend uchun. To‘lov, shartnoma, KYC yoki soliq tekshiruvlarida qonun talab qilgan haqiqiy ma’lumotlardan foydalaning. Profil telefonda Android Keystore orqali shifrlanadi."
                textSize = 12f
                setTextColor(Color.DKGRAY)
            })
            addView(alias); addView(service); addView(skills); addView(hours); addView(budget)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION — MAXFIY BIZNES PROFILI")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("SHIFRLAB SAQLASH") { _, _ ->
                val json = JSONObject()
                    .put("brand_alias", alias.text.toString().trim())
                    .put("service", service.text.toString().trim())
                    .put("skills", skills.text.toString().trim())
                    .put("hours_per_day", hours.text.toString().trim())
                    .put("budget_uzs", budget.text.toString().trim())
                try {
                    vault.put("business_profile", json.toString())
                    Toast.makeText(this, "Biznes profili shifrlab saqlandi", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Shifrlash xatosi: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("PROFILNI O‘CHIRISH") { _, _ ->
                vault.remove("business_profile")
                Toast.makeText(this, "Biznes profili o‘chirildi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun startIncomeBusinessPlan() {
        val vault = ArionPrivateStore(this)
        val profile = runCatching { JSONObject(vault.get("business_profile") ?: "{}") }.getOrElse { JSONObject() }
        if (profile.optString("brand_alias").isBlank() || profile.optString("service").isBlank()) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Avval biznes profilini to‘ldiring")
                .setMessage("ARION sizning brend nomingiz va taklif qiladigan xizmatingizni bilishi kerak. Profil telefonda shifrlanib saqlanadi.")
                .setPositiveButton("PROFILNI TO‘LDIRISH") { _, _ -> openPrivateBusinessProfile() }
                .setNegativeButton("BEKOR", null)
                .show()
            return
        }
        val prompt = """
            Sen ARION mustaqil biznes agentisan. Maqsad: foydalanuvchining ommaviy brendi ostida qonuniy, real va kichik xarajatli daromad loyihasini yo‘lga qo‘yish.
            Brend nomi: ${profile.optString("brand_alias")}
            Xizmat/mahsulot: ${profile.optString("service")}
            Ko‘nikmalar: ${profile.optString("skills", "ko‘rsatilmagan")}
            Kunlik vaqt: ${profile.optString("hours_per_day", "ko‘rsatilmagan")} soat
            Boshlang‘ich budjet: ${profile.optString("budget_uzs", "0")} so‘m.
            Hozir internetga ulanmagansan. Real mijozlar, bugungi bozor talabi, platforma qoidalari yoki to‘lov imkoniyatlarini tekshirilgan deb ko‘rsatma. Faqat umumiy bilim asosida biznes g‘oyasi, xizmat namunasi va bajariladigan reja tuz. Noma’lum narx va foydani taxmin deb belgilab, manba yoki havolani to‘qima.
            Natijada: 1) eng yaxshi 2 biznes modeli; 2) birinchi sotiladigan aniq xizmat yoki raqamli mahsulot; 3) 7 kunlik bajariladigan reja; 4) mijoz topish uchun platformalar va to‘g‘ridan-to‘g‘ri manbalar; 5) tayyor reklama matni va mijozga yuboriladigan xabar qoralamasi; 6) xarajat, narx va ehtimoliy foyda taxminlarini alohida ko‘rsat; 7) pulni O‘zbekistonda qonuniy olish variantlari.
            Bu javob internetdan tekshirilmagan dastlabki loyiha ekanini aniq yoz. Platforma qoidalari, bozor talabi, mijozlar va to‘lov yo‘llarini keyin rasmiy manbalardan tekshirish kerak. Havolalarni to‘qima. Daromadni kafolatlama. Brend taxallusidan ommaviy marketingda foydalanish mumkin, lekin shartnoma, KYC, bank va soliq talablarida haqiqiy ma’lumot ishlatilishi shart.
            ARION hozircha akkaunt ochmaydi, mijozlarga xabar yubormaydi, buyurtma qabul qilmaydi, pul sarflamaydi, pul o‘tkazmaydi va savdo qilmaydi. Bular uchun alohida foydalanuvchi tasdig‘i talab qilinadi. Avval eng kam xarajatli, amalda boshlash mumkin bo‘lgan yo‘lni tanla.
            Javobni sodda o‘zbek tilida, tekshirilmagan faktlarni alohida belgilab va birinchi bajariladigan qadam bilan ber.
        """.trimIndent()
        addMessage("Siz", "ARION, ${profile.optString("brand_alias")} brendi uchun daromad loyihasini boshlash.")
        status.text = "Mahalliy model biznes rejasini tuzyapti… "
        askBackend(prompt, true)
    }

    private fun openVpnSettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "VPN sozlamalari ochilmadi", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Mahalliy model daromad g‘oyalarini umumiy bilim asosida tahlil qiladi; internet qidiruvi yo‘q.
    private fun openIncomeOpportunities() {
        val choices = arrayOf(
            "Mikro-topshiriqlar va AI ma’lumot ishlari",
            "Freelance va masofaviy buyurtmalar",
            "Reklama, affiliate va hamkorlik dasturlari",
            "Mijoz topish va onlayn xizmatlar",
            "Kripto bozor tahlili (faqat demo/paper trading)",
            "Barcha yo‘nalishlarni birgalikda tekshirish"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION — DAROMAD IMKONIYATLARI")
            .setItems(choices) { _, which ->
                val selected = choices[which]
                val scope = if (which == 5) choices.dropLast(1).joinToString("; ") else selected
                val prompt = """
                    Quyidagi yo‘nalish bo‘yicha O‘zbekistonda boshlash mumkin bo‘lgan daromad g‘oyalarini umumiy bilim asosida tahlil qil: $scope.
                    Hozir internetga ulanmagansan. Shuning uchun platformalarning bugungi holati, to‘lovlari yoki O‘zbekistondan qabul qilishini tasdiqlama. Har bir variant uchun:
                    1) platforma nomi; URLni bilmasang, manzilni to‘qima;
                    2) qanday topshiriq bajariladi va haq qanday hisoblanadi;
                    3) O‘zbekistondan ro‘yxatdan o‘tish/ishlash mumkinmi;
                    4) pul yechish usullari, minimal limit va mavjud cheklovlar;
                    5) real to‘lov dalili yoki rasmiy tarif bormi;
                    6) xavf, firibgarlik belgilari va foydalanuvchi bajarishi kerak bo‘lgan birinchi qadam.
                    3 ta ehtimoliy variant taklif qil. URL yoki to‘lov shartlarini to‘qima. Ularni tekshirilgan deb atama; amaldagi to‘lov va O‘zbekistonda ishlash shartlarini internet orqali keyin tekshirish zarurligini yoz. Oldindan depozit talab qiladigan shubhali takliflarni chiqarib tashla. Soxta akkaunt, CAPTCHA, KYC yoki platforma qoidalarini chetlab o‘tishni tavsiya qilma.
                    Kripto bo‘yicha faqat bozor ma’lumoti, xavf va demo/paper tradingni tushuntir; real savdo, depozit yoki pul o‘tkazma qilma. Hech qanday platformaga Sardor nomidan ro‘yxatdan o‘tma yoki xabar yuborma.
                    Javobni o‘zbek tilida, qisqa taqqoslash jadvali bilan ber. Internetdan tasdiqlanmaganini ochiq yoz; aniq URL yoki manba havolasini to‘qima. Eng xavfsiz boshlang‘ich 1–2 variantni alohida tavsiya qil.
                """.trimIndent()
                addMessage("Siz", "Daromad imkoniyatlarini mahalliy bilim asosida tahlil qil: $scope")
                status.text = "Mahalliy model daromad g‘oyalarini tahlil qilyapti… "
                askBackend(prompt, true)
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun showAgentTaskDialog() {
        val title = EditText(this).apply { hint = "Topshiriq nomi"; textSize = 15f }
        val detail = EditText(this).apply { hint = "Nima qilish kerak?"; minLines = 3; gravity = Gravity.TOP; textSize = 14f }
        val type = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Mahalliy matn tahlili", "Xabar qoralamasi", "Buyurtma loyihasi"))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(4))
            addView(title); addView(type); addView(detail)
        }
        android.app.AlertDialog.Builder(this).setTitle("YANGI AGENT TOPSHIRIG‘I").setView(box)
            .setPositiveButton("AVTOMATIK BAJARISH") { _, _ ->
                val name = title.text.toString().trim()
                val info = detail.text.toString().trim()
                if (name.isBlank() || info.isBlank()) {
                    Toast.makeText(this, "Topshiriq nomi va tafsilotini kiriting", Toast.LENGTH_LONG).show()
                } else {
                    val actionType = when (type.selectedItemPosition) {
                        1 -> AgentActionType.DRAFT_MESSAGE
                        2 -> AgentActionType.CREATE_ORDER_DRAFT
                        else -> AgentActionType.RESEARCH
                    }
                    val task = agentCore.submit(info, AgentAction(title = name, details = info, type = actionType))
                    if (task.state == AgentTaskState.READY) {
                        addMessage("Siz", "Agent topshirig‘i: $name")
                        addMessage("ARION", "Topshiriq telefon ichidagi ARION modelida bajarilmoqda…")
                        executeAgentTask(task)
                    } else {
                        addMessage("ARION", "Bu amal xavfsizlik sababli tasdiq kutmoqda.")
                    }
                }
            }.setNegativeButton("BEKOR", null).show()
    }

    // Local-only drafting and analysis run on-device; external research is not claimed.
    // Messages, orders, money transfers, contracts and real trades are never submitted automatically.
    private fun executeAgentTask(task: AgentTask) {
        if (!arionBpeNeuralCore.isReady()) {
            addMessage("ARION", "Mahalliy agent topshiriqlarini bajarish uchun avval telefon ichidagi ARION modelini o‘qiting.")
            return
        }
        status.text = "ARION mahalliy topshiriqni bajaryapti…"
        thread(name = "arion-local-agent-task") {
            val completed = agentCore.execute(task.id, object : AgentActionExecutor {
                override fun execute(action: AgentAction): String {
                    val prompt = "Sen ARIONning telefon ichidagi tajriba modelisan. Quyidagi vazifa uchun qisqa qoralama tuz. Faktlarni to‘qima; internetdan tekshirdim deb aytma.\nVazifa: ${action.title}\nTafsilot: ${action.details}\nNatija:"
                    return arionBpeNeuralCore.generate(prompt, 240)
                }
            })
            runOnUiThread {
                status.text = ""
                if (completed.state == AgentTaskState.COMPLETED) {
                    addMessage("ARION", "Mahalliy topshiriq natijasi (tajriba modeli):\n\n${completed.result}")
                } else {
                    addMessage("ARION", "Topshiriq bajarilmadi: ${completed.result ?: completed.state}")
                }
            }
        }
    }

    private fun showAgentTasks() {
        val tasks = agentCore.getTasks()
        val message = if (tasks.isEmpty()) "Hozircha vazifa yo‘q." else tasks.joinToString("\n\n") {
            "• ${it.action.title}\nHolati: ${it.state}\nTafsilot: ${it.action.details}"
        }
        android.app.AlertDialog.Builder(this).setTitle("AGENT VAZIFALARI")
            .setMessage(message).setPositiveButton("YOPISH", null).show()
    }

    private fun loadAgentLedgerOnce() {
        if (agentLedgerLoaded) return
        val vault = ArionPrivateStore(this)
        val legacyPrefs = getSharedPreferences("arion_agent", Context.MODE_PRIVATE)
        val encryptedRows = vault.get("financial_ledger")
        val rows = try {
            org.json.JSONArray(encryptedRows ?: legacyPrefs.getString("ledger", "[]"))
        } catch (_: Exception) { org.json.JSONArray() }
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            runCatching {
                agentCore.recordLedgerEntry(AgentLedgerEntry(
                    label = row.optString("label"), amountMinor = row.optLong("amount"),
                    currency = row.optString("currency", "UZS"), isIncome = row.optBoolean("income"),
                    timestampEpochMs = row.optLong("time")
                ))
            }
        }
        // Eski ochiq saqlangan daftarni bir marta shifrlangan omborga ko‘chiramiz.
        if (encryptedRows == null && rows.length() > 0) saveAgentLedgerEncrypted()
        legacyPrefs.edit().remove("ledger").apply()
        agentLedgerLoaded = true
    }

    private fun saveAgentLedgerEncrypted() {
        val rows = org.json.JSONArray()
        for (entry in agentCore.getLedger()) {
            rows.put(JSONObject()
                .put("label", entry.label)
                .put("amount", entry.amountMinor)
                .put("currency", entry.currency)
                .put("income", entry.isIncome)
                .put("time", entry.timestampEpochMs))
        }
        ArionPrivateStore(this).put("financial_ledger", rows.toString())
    }

    private fun showAgentLedgerDialog() {
        loadAgentLedgerOnce()
        val label = EditText(this).apply { hint = "Izoh (masalan: xizmat haqi, xarajat)" }
        val amount = EditText(this).apply {
            hint = "Summa"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val currency = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("UZS", "USD", "EUR", "RUB", "USDT"))
        }
        val kind = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Daromad", "Xarajat"))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
            addView(label); addView(amount); addView(currency); addView(kind)
        }
        android.app.AlertDialog.Builder(this).setTitle("MAXFIY MOLIYAVIY DAFTAR").setView(box)
            .setPositiveButton("SHIFRLAB SAQLASH") { _, _ ->
                val value = runCatching {
                    java.math.BigDecimal(amount.text.toString().trim()).movePointRight(2).longValueExact()
                }.getOrNull()
                if (label.text.isNullOrBlank() || value == null || value <= 0L) {
                    Toast.makeText(this, "Izoh va to‘g‘ri summani kiriting", Toast.LENGTH_LONG).show()
                } else {
                    val entry = AgentLedgerEntry(
                        label = label.text.toString().trim(),
                        amountMinor = value,
                        currency = currency.selectedItem.toString(),
                        isIncome = kind.selectedItemPosition == 0
                    )
                    agentCore.recordLedgerEntry(entry)
                    try {
                        saveAgentLedgerEncrypted()
                        Toast.makeText(this, "Moliyaviy yozuv Android Keystore bilan shifrlab saqlandi", Toast.LENGTH_LONG).show()
                        showAgentLedgerSummary()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Shifrlab saqlash xatosi: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
                }
            }.setNegativeButton("BEKOR", null).show()
    }

    private fun showAgentLedgerSummary() {
        loadAgentLedgerOnce()
        val entries = agentCore.getLedger()
        val currencies = entries.map { it.currency.uppercase() }.distinct().sorted()
        val fmt = java.text.NumberFormat.getNumberInstance(java.util.Locale("uz", "UZ")).apply {
            maximumFractionDigits = 2
            minimumFractionDigits = 0
        }
        val sections = currencies.map { code ->
            val income = entries.filter { it.isIncome && it.currency.equals(code, true) }.sumOf { it.amountMinor }
            val expense = entries.filter { !it.isIncome && it.currency.equals(code, true) }.sumOf { it.amountMinor }
            val recent = entries.filter { it.currency.equals(code, true) }.takeLast(5).asReversed().joinToString("\n") {
                (if (it.isIncome) "+ " else "− ") + fmt.format(it.amountMinor / 100.0) + " " + code + " — " + it.label
            }
            "$code\nDaromad: ${fmt.format(income / 100.0)}\nXarajat: ${fmt.format(expense / 100.0)}\nSof natija: ${fmt.format((income - expense) / 100.0)}\n$recent"
        }
        val body = if (sections.isEmpty()) "Hali moliyaviy yozuv yo‘q." else sections.joinToString("\n\n")
        android.app.AlertDialog.Builder(this).setTitle("SHIFRLANGAN MOLIYAVIY HISOB")
            .setMessage(body).setPositiveButton("YOPISH", null).show()
    }

    private fun openMemory() {
        val prefs = getSharedPreferences("arion_memory", Context.MODE_PRIVATE)
        val editor = EditText(this).apply {
            hint = "ARION eslab qolishi kerak bo'lgan ma'lumotlar"
            setText(prefs.getString("notes", "").orEmpty())
            minLines = 4
            maxLines = 8
            textSize = 16f
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
            addView(TextView(this@MainActivity).apply {
                text = "Bu eslatmalar telefon xotirasida saqlanadi."
                textSize = 13f
                setTextColor(Color.GRAY)
            })
            addView(editor)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION XOTIRASI")
            .setView(box)
            .setPositiveButton("SAQLASH") { _, _ ->
                prefs.edit().putString("notes", editor.text.toString()).apply()
                Toast.makeText(this, "Xotira saqlandi", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("TOZALASH") { _, _ ->
                prefs.edit().remove("notes").apply()
                Toast.makeText(this, "Xotira tozalandi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    // ARION o'zini rivojlantirish markazi: foydalanuvchi nazoratidagi bilim, fikr va diagnostika.
    private fun openSelfDevelopment() {
        val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        panel.addView(TextView(this).apply {
            text = "ARION o‘z faoliyatini tahlil qiladi, siz bergan fikr va bilimlarni saqlaydi hamda yaxshilanish rejasini taklif qiladi. Bu modelni avtomatik qayta o‘qitmaydi; saqlangan qaydlar keyingi suhbatlarda hisobga olinadi."
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, 0, 0, dp(12))
        })

        fun actionCard(title: String, detail: String, action: () -> Unit) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(Color.rgb(246, 248, 251), 14)
                isClickable = true
                isFocusable = true
            }
            card.addView(TextView(this).apply {
                text = title
                textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 45, 60))
            })
            card.addView(TextView(this).apply {
                text = detail
                textSize = 12f
                setTextColor(Color.GRAY)
                setPadding(0, dp(3), 0, 0)
            })
            card.setOnClickListener { action() }
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(8)
            })
        }

        lateinit var dialog: android.app.AlertDialog
        actionCard("🔎  O‘zini tahlil qilish", "Kuchli va yaxshilanishi kerak bo‘lgan tomonlarini tahlil qiladi.") {
            dialog.dismiss()
            sendDevelopmentTask("ARION, o‘z faoliyatingni halol tahlil qil. Hozirgi imkoniyatlaring, cheklovlaring, javob sifati, xatolar xavfi va foydalanuvchiga foydangni ajratib ko‘rsat. Haqiqiy ma’lumot bilan taxminni farqla. 5 ta aniq yaxshilanish taklifini ustuvorlik bo‘yicha ber. O‘zingda yo‘q imkoniyat bor deb da’vo qilma.")
        }
        actionCard("🗺  Rivojlanish rejasi", "Keyingi bosqichlar uchun aniq va bosqichma-bosqich reja tuzadi.") {
            dialog.dismiss()
            sendDevelopmentTask("ARION uchun amaliy rivojlanish rejasini tuz. Avval ishonchlilik va mavjud funksiyalarni saqlash, keyin xotira, tahlil, bilimlar bazasi, diagnostika va xavfsiz yangilanishni bosqichlarga ajrat. Har bosqichda maqsad, kerakli ish, sinov mezoni va xavfni yoz. Hozirgi Android ilova imkoniyatlaridan tashqaridagi ishlarni aniq belgilab qo‘y.")
        }
        actionCard("📚  Yangi bilim qo‘shish", "Siz kiritgan qoida yoki ma’lumotni keyingi suhbatlar uchun saqlaydi.") {
            dialog.dismiss()
            showDevelopmentNoteDialog("YANGI BILIM", "learning_notes", "ARION bilishi kerak bo‘lgan ma’lumot yoki qoida")
        }
        actionCard("📝  Xato yoki taklif bildirish", "ARION javobidagi xato va takliflaringizni saqlaydi.") {
            dialog.dismiss()
            showDevelopmentNoteDialog("FIKR VA XATOLAR", "feedback_notes", "Qaysi xato yoki kamchilikni tuzatish kerak?")
        }
        actionCard("💡  ARIONdan rivojlanish taklifi olish", "ARION o‘z imkoniyatlarini tahlil qilib, yaxshilanish takliflarini beradi.") {
            dialog.dismiss()
            sendDevelopmentTask("ARION, hozirgi ilova imkoniyatlaring va cheklovlaringni hisobga olib, xavfsiz va amaliy 5 ta rivojlanish taklifini tuz. Har bir taklif uchun foyda, kerakli kod o‘zgarishi, sinov usuli va xavfni yoz. O‘zing mustaqil bajara olmaydigan ishlarni ochiq ayt. Hech qanday o‘zgarish tasdiqlangan deb hisoblama.")
        }
        actionCard("🛠  Yangi o‘zgarish taklif qilish", "ARIONni yaxshilash uchun taklif yoki tuzatish talabini kiriting.") {
            dialog.dismiss()
            showChangeRequestDialog()
        }
        actionCard("📋  Takliflarni boshqarish", "Har bir o‘zgarishni tasdiqlash yoki rad etish faqat sizning qo‘lingizda.") {
            dialog.dismiss()
            showChangeRequests()
        }
        actionCard("🔐  Boshqaruv va ruxsatlar", "Avtomatik kod o‘zgartirish va avtomatik APK o‘rnatish o‘chirilgan.") {
            dialog.dismiss()
            showChangeControlInfo()
        }
        actionCard("🩺  Tizim diagnostikasi", "Ilovaning asosiy ruxsatlari va saqlangan rivojlanish qaydlarini tekshiradi.") {
            dialog.dismiss()
            showDevelopmentDiagnostics()
        }
        actionCard("📖  Rivojlanish qaydlari", "Saqlangan bilimlar va fikrlarni ko‘rish yoki tozalash.") {
            dialog.dismiss()
            showDevelopmentNotes()
        }

        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("ARION — O‘ZINI RIVOJLANTIRISH")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("YOPISH", null)
            .create()
        dialog.show()
    }

    private fun showChangeControlInfo() {
        val message = "ARION o‘zgarishlarni taklif qilishi va qayd etishi mumkin.\n\n" +
            "• Takliflar sizning roziligingizsiz tasdiqlanmaydi.\n" +
            "• Tasdiqlash — taklifni ishlab chiqish uchun siz bergan ruxsat qaydi.\n" +
            "• Ilova hozircha o‘z Kotlin kodini o‘zi tahrirlay olmaydi.\n" +
            "• Kodni o‘zgartirish, sinash va yangi APK yig‘ish alohida ishlab chiqish jarayonida bajariladi.\n" +
            "• APKni telefonga o‘rnatish qarori ham sizda qoladi.\n\n" +
            "Xavfsizlik: avtomatik kod yozish, avtomatik yangilash va avtomatik o‘rnatish yoqilmagan."
        android.app.AlertDialog.Builder(this)
            .setTitle("SARDOR — ASOSIY BOSHQARUV")
            .setMessage(message)
            .setPositiveButton("TUSHUNDIM", null)
            .show()
    }

    private fun showChangeRequestDialog() {
        val titleInput = EditText(this).apply { hint = "Taklif nomi"; textSize = 15f }
        val detailInput = EditText(this).apply {
            hint = "Nimani o‘zgartirish kerakligini batafsil yozing"
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP
            textSize = 14f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
            addView(titleInput)
            addView(detailInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("YANGI O‘ZGARISH TAKLIFI")
            .setView(box)
            .setPositiveButton("TAKLIFNI SAQLASH") { _, _ ->
                val title = titleInput.text.toString().trim()
                val detail = detailInput.text.toString().trim()
                if (title.isBlank() || detail.isBlank()) {
                    Toast.makeText(this, "Taklif nomi va izohini kiriting", Toast.LENGTH_LONG).show()
                } else {
                    val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
                    val requests = try {
                        org.json.JSONArray(prefs.getString("change_requests", "[]").orEmpty())
                    } catch (_: Exception) { org.json.JSONArray() }
                    requests.put(JSONObject()
                        .put("id", System.currentTimeMillis().toString())
                        .put("title", title)
                        .put("detail", detail)
                        .put("status", "KUTILMOQDA")
                        .put("created_at", System.currentTimeMillis()))
                    val trimmed = org.json.JSONArray()
                    val start = (requests.length() - 30).coerceAtLeast(0)
                    for (i in start until requests.length()) trimmed.put(requests.getJSONObject(i))
                    prefs.edit().putString("change_requests", trimmed.toString()).apply()
                    Toast.makeText(this, "Taklif saqlandi. Tasdiqlash sizning qo‘lingizda.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("BEKOR", null)
            .show()
    }

    private fun showChangeRequests() {
        val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
        val requests = try {
            org.json.JSONArray(prefs.getString("change_requests", "[]").orEmpty())
        } catch (_: Exception) { org.json.JSONArray() }
        if (requests.length() == 0) {
            android.app.AlertDialog.Builder(this)
                .setTitle("O‘ZGARISH TAKLIFLARI")
                .setMessage("Hozircha taklif yo‘q. Avval yangi taklif kiriting.")
                .setPositiveButton("YOPISH", null)
                .show()
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        for (i in requests.length() - 1 downTo 0) {
            val item = requests.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val title = item.optString("title", "Nomsiz taklif")
            val detail = item.optString("detail")
            val state = item.optString("status", "KUTILMOQDA")
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(Color.rgb(246, 248, 251), 12)
            }
            card.addView(TextView(this).apply {
                text = title
                textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 45, 60))
            })
            card.addView(TextView(this).apply {
                text = "$state\n$detail"
                textSize = 13f
                setTextColor(Color.DKGRAY)
                setPadding(0, dp(4), 0, dp(8))
            })
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val approve = Button(this).apply {
                text = "TASDIQLASH"
                isEnabled = state == "KUTILMOQDA"
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("TASDIQLAYSIZMI?")
                        .setMessage("Siz ushbu taklifni ishlab chiqish uchun ma’qullaysiz. Bu tugma ilova kodini o‘zi o‘zgartirmaydi.")
                        .setPositiveButton("HA, RUXSAT BERAMAN") { _, _ ->
                            setChangeRequestStatus(id, "TASDIQLANDI")
                            showChangeRequests()
                        }
                        .setNegativeButton("ORTGA", null)
                        .show()
                }
            }
            val reject = Button(this).apply {
                text = "RAD ETISH"
                isEnabled = state == "KUTILMOQDA"
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("TAKLIFNI RAD ETASIZMI?")
                        .setPositiveButton("RAD ETISH") { _, _ ->
                            setChangeRequestStatus(id, "RAD ETILDI")
                            showChangeRequests()
                        }
                        .setNegativeButton("ORTGA", null)
                        .show()
                }
            }
            buttons.addView(approve, LinearLayout.LayoutParams(0, -2, 1f))
            buttons.addView(reject, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(buttons)
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("TAKLIFLARNI BOSHQARISH")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun setChangeRequestStatus(requestId: String, newStatus: String) {
        val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
        val old = try {
            org.json.JSONArray(prefs.getString("change_requests", "[]").orEmpty())
        } catch (_: Exception) { org.json.JSONArray() }
        val updated = org.json.JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("id") == requestId) item.put("status", newStatus)
            updated.put(item)
        }
        prefs.edit().putString("change_requests", updated.toString()).apply()
        Toast.makeText(this, "Qaror saqlandi: $newStatus", Toast.LENGTH_SHORT).show()
    }

    private fun sendDevelopmentTask(prompt: String) {
        if (waitingForAnswer) {
            Toast.makeText(this, "Avval joriy javob tugashini kuting", Toast.LENGTH_SHORT).show()
            return
        }
        addMessage("Siz", "🧠 ARION rivojlanish tahlili")
        askBackend(prompt, true)
    }

    private fun showDevelopmentNoteDialog(title: String, key: String, hintText: String) {
        val editor = EditText(this).apply {
            hint = hintText
            minLines = 3
            maxLines = 7
            textSize = 15f
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setView(editor)
            .setPositiveButton("SAQLASH") { _, _ ->
                val value = editor.text.toString().trim()
                if (value.isNotEmpty()) {
                    val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
                    val old = prefs.getString(key, "").orEmpty()
                    val updated = (old.lines().filter { it.isNotBlank() } + "• $value")
                        .takeLast(20).joinToString("\n")
                    prefs.edit().putString(key, updated).apply()
                    Toast.makeText(this, "Rivojlanish qaydi saqlandi", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("BEKOR", null)
            .show()
    }

    private fun showDevelopmentNotes() {
        val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
        val learning = prefs.getString("learning_notes", "").orEmpty()
        val feedback = prefs.getString("feedback_notes", "").orEmpty()
        val memory = getSharedPreferences("arion_memory", Context.MODE_PRIVATE)
            .getString("notes", "").orEmpty()
        val content = buildString {
            append("SAQLANGAN BILIMLAR\n")
            append(if (learning.isBlank()) "Hozircha yo‘q" else learning)
            append("\n\nFIKR VA XATOLAR\n")
            append(if (feedback.isBlank()) "Hozircha yo‘q" else feedback)
            append("\n\nSHAXSIY XOTIRA\n")
            append(if (memory.isBlank()) "Hozircha yo‘q" else memory)
        }
        val view = TextView(this).apply {
            text = content
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setTextIsSelectable(true)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION RIVOJLANISH QAYDLARI")
            .setView(ScrollView(this).apply { addView(view) })
            .setNeutralButton("QAYDLARNI TOZALASH") { _, _ ->
                prefs.edit().remove("learning_notes").remove("feedback_notes").apply()
                Toast.makeText(this, "Rivojlanish qaydlari tozalandi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun showDevelopmentDiagnostics() {
        val prefs = getSharedPreferences("arion_development", Context.MODE_PRIVATE)
        val ownModelReady = arionBpeNeuralCore.isReady()
        val localServerReady = isLocalServerServiceRunning()
        val micReady = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val speechReady = SpeechRecognizer.isRecognitionAvailable(this)
        val learningCount = prefs.getString("learning_notes", "").orEmpty()
            .lines().count { it.trim().startsWith("•") }
        val feedbackCount = prefs.getString("feedback_notes", "").orEmpty()
            .lines().count { it.trim().startsWith("•") }
        val version = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "noma’lum"
        } catch (_: Exception) { "noma’lum" }
        val report = "Ilova versiyasi: $version\n" +
            "ARION o‘z modeli: " + (if (ownModelReady) "o‘qitilgan ✓" else "hali o‘qitilmagan !") + "\n" +
            "Telefon ichidagi server: " + (if (localServerReady) "ishlayapti ✓" else "to‘xtagan !") + "\n" +
            "Mikrofon ruxsati: " + (if (micReady) "berilgan ✓" else "berilmagan !") + "\n" +
            "Ovoz aniqlash xizmati: " + (if (speechReady) "mavjud ✓" else "topilmadi !") + "\n" +
            "Saqlangan bilimlar: $learningCount ta\n" +
            "Fikr va xatolar: $feedbackCount ta\n\n" +
            "Tekshiruv telefon ichida bajarildi; tashqi AI API chaqirilmadi."
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION DIAGNOSTIKASI")
            .setMessage(report)
            .setPositiveButton("YOPISH", null)
            .show()
    }

    // Cheklangan telefon agenti: faqat foydalanuvchi aniq buyurgan xavfsiz Android amallarini taklif qiladi.
    // Qo‘ng‘iroq va SMS avtomatik yuborilmaydi — faqat telefon terish/yozish oynasi ochiladi.
    private fun handleDeviceCommand(raw: String): Boolean {
        val q = raw.trim()
        val lower = q.lowercase()
        var title = ""
        var description = ""
        var launch: (() -> Unit)? = null

        fun openWeb(url: String, label: String) {
            title = "$label ochilsinmi?"
            description = "ARION telefoningizda brauzerni ochadi. Keyingi amalni o‘zingiz bajarasiz."
            launch = { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
        }

        when {
            lower in listOf("brauzerni och", "internetni och", "google och", "brauzer och") ->
                openWeb("https://www.google.com", "Google")
            lower in listOf("youtube och", "yutub och", "youtube ni och") ->
                openWeb("https://www.youtube.com", "YouTube")
            lower in listOf("sozlamalarni och", "telefon sozlamalarini och", "nastroykani och") -> {
                title = "Telefon sozlamalari ochilsinmi?"
                description = "ARION Android sozlamalari oynasini ochadi."
                launch = { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            }
            lower.startsWith("xaritani och") || lower.startsWith("google xarita och") -> {
                val place = q.substringAfter("och", "").trim()
                val uri = if (place.isBlank()) android.net.Uri.parse("geo:0,0")
                    else android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(place))
                title = "Xarita ochilsinmi?"
                description = if (place.isBlank()) "Xarita ilovasi ochiladi." else "Xaritada «$place» qidiriladi."
                launch = { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
            lower.startsWith("raqamga qo'ng'iroq qil ") ||
                lower.startsWith("raqamga qo‘ng‘iroq qil ") ||
                lower.startsWith("telefon qil ") -> {
                val number = q.substringAfterLast(" ").filter { it.isDigit() || it == '+' }
                if (number.length < 7) return false
                title = "Raqam terish oynasi ochilsinmi?"
                description = "$number raqamiga qo‘ng‘iroq qilish oynasi ochiladi. Qo‘ng‘iroqni o‘zingiz tasdiqlaysiz."
                launch = { startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$number"))) }
            }
            else -> return false
        }

        val action = launch ?: return false
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(description)
            .setPositiveButton("HA, OCH") { _, _ ->
                try {
                    action()
                    addMessage("ARION", "Bajarildi: kerakli telefon oynasini ochdim. Yakuniy amalni o‘zingiz tasdiqlang.")
                } catch (e: Exception) {
                    addMessage("ARION", "Bu amalni ochib bo‘lmadi: ${e.localizedMessage ?: "mos ilova topilmadi"}.")
                }
            }
            .setNegativeButton("BEKOR", null)
            .show()
        return true
    }

    private fun openWeather() {
        val uri = android.net.Uri.parse("https://www.google.com/search?q=bugungi+ob-havo")
        startActivity(Intent(Intent.ACTION_VIEW, uri))
    }

    private fun openInternetSearch() {
        val queryInput = EditText(this).apply {
            hint = "Nimani qidiramiz?"
            textSize = 16f
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION — MAHALLIY TAHLIL")
            .setMessage("Savol telefon ichidagi ARION modeliga beriladi. Hozircha internetdan yangi manba qidirilmaydi.")
            .setView(queryInput)
            .setPositiveButton("QIDIRISH VA TAHLIL") { _, _ ->
                val query = queryInput.text.toString().trim()
                if (query.isNotEmpty() && !waitingForAnswer) {
                    addMessage("Siz", "Internetdan qidirib tahlil qil: $query")
                    askBackend("Internetdan qidirib, topilgan manbalar asosida tahlil qil: $query", true)
                }
            }
            .setNegativeButton("BEKOR", null)
            .show()
    }

    private fun openPhoneSettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, "Telefon sozlamalari ochilmadi", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createTxtFile() {
        val nameInput = EditText(this).apply {
            hint = "Fayl nomi"
            setText("arion_eslatma")
            textSize = 16f
        }
        val bodyInput = EditText(this).apply {
            hint = "Fayl matni"
            minLines = 4
            maxLines = 10
            gravity = Gravity.TOP
            textSize = 16f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
            addView(nameInput)
            addView(bodyInput)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("TXT FAYL YARATISH")
            .setView(box)
            .setPositiveButton("SAQLASH") { _, _ ->
                var name = nameInput.text.toString().trim().ifEmpty { "arion_eslatma" }
                name = name.replace(Regex("[^A-Za-z0-9_-]"), "_")
                if (!name.endsWith(".txt")) name += ".txt"
                pendingTxtName = name
                pendingTxtContent = bodyInput.text.toString()
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, pendingTxtName)
                }
                try {
                    startActivityForResult(intent, 705)
                } catch (e: Exception) {
                    Toast.makeText(this, "TXT saqlash oynasi ochilmadi", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("BEKOR", null)
            .show()
    }

    private fun chooseImage() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "Rasm tanlash"), 704)
        } catch (_: Exception) {
            Toast.makeText(this, "Rasm tanlash ochilmadi", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleMenuActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            704 -> {
                Toast.makeText(
                    this,
                    "Rasm tanlandi. Hozirgi server versiyasida rasm tahlili ulanmagan.",
                    Toast.LENGTH_LONG
                ).show()
                addMessage("ARION", "Rasm tanlandi. Rasmni tahlil qilish uchun tasvirni serverga yuborish funksiyasi kerak.")
            }
            705 -> {
                try {
                    contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(pendingTxtContent.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("Faylni yozish oqimi ochilmadi")
                    Toast.makeText(this, "TXT fayl saqlandi: $pendingTxtName", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "TXT saqlash xatosi: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
            706 -> {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 2 * 1024 * 1024) { "TXT fayl 2 MB dan katta." }
                            out.write(buffer, 0, count)
                        }
                        out.toByteArray()
                    } ?: throw IllegalStateException("Faylni o‘qib bo‘lmadi")
                    val text = String(bytes, Charsets.UTF_8)
                    val result = arionTrainingCorpus.add(text)
                    Toast.makeText(this, "TXT ARION o‘quv xotirasiga qo‘shildi. Hujjatlar: ${result.documents}", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "TXT import xatosi: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    @Deprecated("Deprecated API; used for document and image picker compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ggufPickerRequestCode && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                thread(name = "arion-gguf-import") {
                    runCatching {
                        val file = ggufModelStore.import(uri)
                        ArionLlamaEngine.load(file.absolutePath, 2, 1024)
                        file
                    }.onSuccess { file ->
                        runOnUiThread {
                            status.text = "Oflayn model tayyor"
                            addMessage("ARION", "GGUF modeli telefonga saqlandi va yuklandi.\nFayl: ${file.name}\nHajmi: ${file.length() / (1024L * 1024L)} MB")
                        }
                    }.onFailure { error ->
                        runOnUiThread {
                            status.text = "Model yuklanmadi"
                            addMessage("ARION", "GGUF model xatosi: ${error.message ?: "noma’lum xato"}")
                        }
                    }
                }
            }
            return
        }
        handleMenuActivityResult(requestCode, resultCode, data)
    }

    private fun openGgufModelPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "application/x-gguf"))
        }
        try {
            startActivityForResult(intent, ggufPickerRequestCode)
        } catch (error: Exception) {
            Toast.makeText(this, "Model tanlash oynasi ochilmadi: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun newChat() {
        synchronized(chatHistory) { chatHistory.clear() }
        chat.removeAllViews()
        addMessage("ARION", "Yangi suhbat boshlandi. Sizga qanday yordam beray?")
    }

    private fun sendMessage() {
        val question = input.text.toString().trim()
        if (question.isEmpty() || waitingForAnswer) return
        input.setText("")
        hideKeyboard()
        input.clearFocus()
        addMessage("Siz", question)
        val replyWithMadina = liveMode
        if (replyWithMadina) {
            voicePaused = true
            listening = false
            try { recognizer?.cancel() } catch (_: Exception) {}
        }
        askBackend(question, true)
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }


    private fun openLocalModelManager() {
        val ownReady = arionBpeNeuralCore.isReady()
        val modelFile = File(filesDir, "arion_neural/arion-phone-bpe.arn")
        val corpus = arionTrainingCorpus.status()
        val tokenizerFile = File(filesDir, "arion_neural/arion-tokenizer.bpe")
        val tokenizerInfo = runCatching { ArionBpeTokenizer.load(tokenizerFile).vocabularySize }.getOrNull()
        val summary = "ARION modeli: ${if (ownReady) "o‘qitilgan" else "hali o‘qitilmagan"}" +
            "\nModel fayli: ${if (modelFile.isFile) "saqlangan" else "yo‘q"}" +
            "\nO‘quv hujjatlari: ${corpus.documents}" +
            "\nO‘quv xotirasi: ${corpus.bytes} / ${corpus.maxBytes} bayt" +
            "\nBPE lug‘ati: ${tokenizerInfo?.let { "$it token" } ?: "hali yaratilmagan"}" +
            "\nTransformer: " + runCatching {
                val tf = File(filesDir, "arion_neural/arion-transformer.arn")
                val tok = ArionBpeTokenizer.load(tokenizerFile)
                val model = ArionTinyTransformer(tf, tokenizerFile, tok.vocabularySize, 64)
                model.modelDescription()
            }.getOrDefault("hali tayyorlanmagan") +
            "\nMahalliy server: ${if (isLocalServerServiceRunning()) "ishlayapti" else "to‘xtagan"}" +
            "\nManzil: http://127.0.0.1:18765" +
            "\n\nBu kichik tajribaviy telefon modeli; katta, sifatli suhbat modeli emas. O‘quv matnlari telefonning shaxsiy xotirasida saqlanadi."

        // Android AlertDialog does not reliably display setMessage() together with setItems().
        // Put the primary training action on a visible button and keep the other actions separate.
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION — TELEFON ICHIDAGI TIZIM")
            .setMessage(summary)
            .setPositiveButton("O‘QUV MATNINI QO‘SHISH VA O‘QITISH") { _, _ ->
                showOwnModelTrainingDialog()
            }
            .setNeutralButton("BOSHQA AMALLAR") { _, _ ->
                showLocalModelActions(modelFile)
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun showLocalModelActions(modelFile: File) {
        val actions = arrayOf(
            "Model va o‘quv xotirasi holati",
            "Mahalliy serverni qayta ishga tushirish",
            "O‘quv matnlarini tozalash"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("ARION TELEFON MODELI — AMALLAR")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val s = arionTrainingCorpus.status()
                        val info = "Model: ${if (arionBpeNeuralCore.isReady()) "o‘qitilgan" else "hali o‘qitilmagan"}\n" +
                            "O‘quv hujjatlari: ${s.documents}\nSaqlangan matn: ${s.bytes} bayt\n" +
                            "Model fayli: ${if (modelFile.isFile) modelFile.length() else 0} bayt\n" +
                            "Barcha ma’lumotlar ilovaning ichki xotirasida."
                        android.app.AlertDialog.Builder(this).setTitle("ARION HOLATI").setMessage(info)
                            .setPositiveButton("YOPISH", null).show()
                    }
                    1 -> {
                        startLocalServerService(ArionLocalServerService.ACTION_RESTART)
                        Toast.makeText(this, "Mahalliy serverni qayta ishga tushirish so‘rovi yuborildi", Toast.LENGTH_SHORT).show()
                    }
                    2 -> android.app.AlertDialog.Builder(this)
                        .setTitle("O‘QUV MATNLARINI TOZALASH")
                        .setMessage("Saqlangan o‘quv matnlari o‘chiriladi. O‘qitilgan model vaznlari o‘chmaydi.")
                        .setPositiveButton("TOZALASH") { _, _ ->
                            arionTrainingCorpus.clear()
                            Toast.makeText(this, "O‘quv matnlari tozalandi", Toast.LENGTH_SHORT).show()
                        }.setNegativeButton("BEKOR", null).show()
                }
            }
            .setNegativeButton("YOPISH", null)
            .show()
    }

    private fun showOwnModelTrainingDialog() {
        val editor = EditText(this).apply {
            hint = "O‘zingiz yozgan yoki foydalanishga huquqingiz bor o‘zbekcha matnni kiriting. Savol-javob, izoh va tushuntirishlar foydali. Kamida 80 ta belgi."
            minLines = 8
            maxLines = 14
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextSize(14f)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
            addView(TextView(this@MainActivity).apply {
                text = "Matnni shu yerga yozing yoki telefon xotirasidan TXT fayl import qiling. Matn ARIONning ichki xotirasiga saqlanadi. Kichik Transformer token embedding, attention, FFN va normalizatsiya qatlamlari bilan birga tajribaviy tarzda o‘qitiladi; bu hali katta suhbat modeli emas."
                textSize = 12f
                setTextColor(Color.DKGRAY)
            })
            addView(editor, LinearLayout.LayoutParams(-1, dp(220)))
        }
        val dialog = android.app.AlertDialog.Builder(this).setTitle("ARION — BILIM QO‘SHISH")
            .setView(box).setPositiveButton("SAQLASH VA O‘QITISH", null)
            .setNeutralButton("TELEFONDAN TXT OLISH") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                }
                try {
                    startActivityForResult(intent, 706)
                } catch (e: Exception) {
                    Toast.makeText(this, "TXT tanlash oynasi ochilmadi: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("BEKOR", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val trainingText = editor.text.toString()
                try {
                    arionTrainingCorpus.add(trainingText)
                } catch (e: Exception) {
                    editor.error = e.message ?: "Matnni saqlab bo‘lmadi"
                    return@setOnClickListener
                }
                dialog.dismiss()
                status.text = "ARION saqlangan bilimlar asosida o‘qiyapti…"
                thread(name = "arion-own-training") {
                    val result = runCatching {
                        val trainText = arionTrainingCorpus.readTailUtf8(64 * 1024)
                        val tokenizerPath = File(filesDir, "arion_neural/arion-tokenizer.bpe")
                        require(trainText.toByteArray(Charsets.UTF_8).size >= 512) {
                            "BPE uchun kamida 512 bayt o‘quv matni kerak."
                        }
                        val transformerFile = File(filesDir, "arion_neural/arion-transformer.arn")
                        // Rebuild the initial vocabulary after enough new text has accumulated.
                        val currentTokenizer = if (tokenizerPath.isFile) {
                            runCatching { ArionBpeTokenizer.load(tokenizerPath) }.getOrNull()
                        } else null
                        val corpusBytes = trainText.toByteArray(Charsets.UTF_8).size
                        if (currentTokenizer == null ||
                            (corpusBytes >= 4096 && currentTokenizer.vocabularySize < 512)) {
                            transformerFile.delete()
                            ArionBpeTokenizer.train(trainText.take(48 * 1024), 512).save(tokenizerPath)
                        }
                        val rnnResult = arionBpeNeuralCore.train(trainText.take(12000), 1)
                        val tokenizer = ArionBpeTokenizer.load(tokenizerPath)
                        val transformer = ArionTinyTransformer(
                            transformerFile, tokenizerPath, tokenizer.vocabularySize, 64
                        )
                        val tokenIds = tokenizer.encode(trainText.take(12000)).take(4096).toIntArray()
                        require(tokenIds.size >= 32) { "Transformer uchun kamida 32 ta token kerak." }
                        // Keep the final 10% completely outside training and use it only
                        // to check whether the model improves on unseen text.
                        val splitAt = (tokenIds.size * 0.9f).toInt().coerceIn(16, tokenIds.size - 2)
                        val trainingTokens = tokenIds.copyOfRange(0, splitAt)
                        val validationTokens = tokenIds.copyOfRange(splitAt - 1, tokenIds.size)
                        val validationBefore = transformer.averageNextTokenLoss(validationTokens)
                        val trainingSteps = ((corpusBytes / 2048) * 32).coerceIn(32, 256)
                        val transformerReport = transformer.trainFullModel(
                            trainingTokens, steps = trainingSteps, learningRate = 0.0003f
                        )
                        val validationAfter = transformer.averageNextTokenLoss(validationTokens)
                        transformer.save()
                        val validationChange = if (validationAfter < validationBefore) "yaxshilandi"
                            else if (validationAfter > validationBefore) "yomonlashdi" else "o‘zgarmadi"
                        "$rnnResult\nTransformer to‘liq blok bo‘yicha o‘qitildi: ${transformerReport.steps} qadam, " +
                            "${transformerReport.totalTrainedTokens} token, " +
                            "o‘qitish loss ${"%.4f".format(java.util.Locale.US, transformerReport.averageLoss)}. " +
                            "Alohida tekshiruv loss: ${"%.4f".format(java.util.Locale.US, validationBefore)} → " +
                            "${"%.4f".format(java.util.Locale.US, validationAfter)} ($validationChange). " +
                            "O‘qitish oynalari butun matn bo‘ylab tarqatildi. Bu kichik tajriba; sifat hali cheklangan."
                    }
                    runOnUiThread {
                        status.text = ""
                        if (result.isSuccess) startLocalServerService(ArionLocalServerService.ACTION_RESTART)
                        val s = arionTrainingCorpus.status()
                        val message = result.getOrElse { "O‘qitish xatosi: ${it.message}" } +
                            "\n\nSaqlangan hujjatlar: ${s.documents}\nKorpus hajmi: ${s.bytes} bayt"
                        android.app.AlertDialog.Builder(this).setTitle("ARION O‘QITISH HOLATI")
                            .setMessage(message).setPositiveButton("YOPISH", null).show()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun askOwnNeuralBackend(question: String, speakAnswer: Boolean) {
        if (waitingForAnswer) return
        waitingForAnswer = true
        status.text = "ARION o‘z telefon modelida ishlayapti…"
        thread(name = "arion-own-inference") {
            val answer = runCatching {
                val memory = getSharedPreferences("arion_memory", Context.MODE_PRIVATE)
                    .getString("notes", "").orEmpty().take(1000)
                val sources = arionTrainingCorpus.searchRelevant(question, 3, 1600)
                val ggufAnswer = if (ArionLlamaEngine.isReady()) runCatching {
                    val prompt = buildString {
                        append("<|im_start|>system\nSen ARION nomli yordamchisan. HAR DOIM ravon, grammatik jihatdan to‘g‘ri, tabiiy o‘zbek tilida (lotin yozuvida) javob ber. Foydalanuvchining savoliga bevosita javob ber; savolni qayta aytma. So‘zlarni buzma, ma’nosiz iboralar tuzma, bir fikrni takrorlama. Oddiy savollarga qisqa va aniq javob ber, kerak bo‘lsa bandlar bilan tushuntir. Hisob-kitobni aniq bajar. Bilmagan narsangni to‘qima va internetga ulanmagan bo‘lsang, internetdan tekshirdim deb aytma. Javobni tugallangan gap bilan yakunla.")
                        if (memory.isNotBlank()) append("\nFoydalanuvchi xotirasi: ").append(memory)
                        if (sources.isNotBlank()) append("\nSaqlangan manbalardan kontekst (tekshirilmagan):\n").append(sources)
                        append("<|im_end|>\n<|im_start|>user\n").append(question)
                        append("<|im_end|>\n<|im_start|>assistant\n")
                    }
                    ArionLlamaEngine.generate(prompt, 128).trim().takeIf { it.isNotBlank() }
                }.getOrNull() else null
                if (!ggufAnswer.isNullOrBlank()) {
                    "ARION QWEN/ GGUF OFLAYN MODELI JAVOBI:\n$ggufAnswer\n\nEslatma: bu telefon ichida ishlayotgan model; muhim faktlarni mustaqil tekshiring."
                } else if (sources.isNotBlank()) {
                    val extracted = arionTrainingCorpus.extractAnswer(question, 4, 1200)
                    if (extracted.isNotBlank()) {
                        "ARIONNING SAQLANGAN MANBALARIDAN TOPILGAN JAVOB:\n$extracted\n\nEslatma: bu asl matndan ajratilgan parchalar; mustaqil tekshirilgan fakt emas."
                    } else {
                        "ARIONNING SAQLANGAN MANBALARIDAN MOS PARCHALAR:\n$sources\n\nEslatma: bu manba matni, avtomatik tasdiqlangan javob emas."
                    }
                } else {
                    // Main chat avval saqlangan manbalarni qidiradi. Manba topilmasa,
                    // to‘liq o‘qitilgan telefon Transformerini ishlatadi; aks holda eski RNN zaxira bo‘ladi.
                    val transformerAnswer = runCatching {
                        val tokenizerPath = File(filesDir, "arion_neural/arion-tokenizer.bpe")
                        val transformerPath = File(filesDir, "arion_neural/arion-transformer.arn")
                        if (!tokenizerPath.isFile || !transformerPath.isFile) return@runCatching null
                        val tokenizer = ArionBpeTokenizer.load(tokenizerPath)
                        val transformer = ArionTinyTransformer(
                            transformerPath, tokenizerPath, tokenizer.vocabularySize, 64
                        )
                        if (!transformer.isFullyTrained()) return@runCatching null
                        val prompt = buildString {
                            append("O‘zbek tilida javob ber. Bilmagan narsangni to‘qima.\n")
                            if (memory.isNotBlank()) append("Foydalanuvchi xotirasi: ").append(memory).append("\n")
                            append("Savol: ").append(question).append("\nARION JAVOBI:")
                        }
                        val promptIds = tokenizer.encode(prompt).takeLast(64).toIntArray()
                        if (promptIds.isEmpty()) return@runCatching null
                        val generated = transformer.generate(promptIds, 48)
                        val suffix = generated.copyOfRange(promptIds.size, generated.size)
                        tokenizer.decode(suffix).trim().takeIf { it.isNotBlank() }
                    }.getOrNull()
                    if (!transformerAnswer.isNullOrBlank()) {
                        "ARION TELEFON TRANSFORMER — TAJRIBAVIY JAVOB:\n$transformerAnswer\n\nEslatma: bu kichik lokal model; javobni muhim qarorlar uchun mustaqil tekshiring."
                    } else if (!arionBpeNeuralCore.isReady()) {
                        "Saqlangan manbalardan mos javob topilmadi. Telefon ichidagi ARION modeli hali o‘qitilmagan. Menyudan «ARION telefon modeli» bo‘limida o‘zingiz foydalanishga haqli bo‘lgan o‘zbekcha matnni qo‘shib, modelni o‘qiting."
                    } else {
                        val prompt = buildString {
                            append("O‘zbek tilida yoz. Ma’lumot yetarli bo‘lmasa, bilmasligingni ay.\n")
                            if (memory.isNotBlank()) append("Foydalanuvchi xotirasi: ").append(memory).append("\n")
                            append("Saqlangan o‘quv matnlaridan mos parcha topilmadi. Umumiy taxminni fakt deb ko‘rsatma.\n")
                            append("Savol: ").append(question).append("\nARION JAVOBI:")
                        }
                        "ARION eski telefon RNN tajriba modeli javobi (ishonchliligi cheklangan):\n" +
                            arionBpeNeuralCore.generate(prompt, 240)
                                .ifBlank { "Model hozircha javob yarata olmadi." }
                    }
                }
            }.getOrElse { "ARION o‘z modeli xabari: ${it.message ?: "noma’lum xato"}" }
            runOnUiThread {
                waitingForAnswer = false
                status.text = ""
                addMessage("ARION", answer)
                if (speakAnswer) speak(speechFriendlyText(answer))
                else if (liveMode) resumeLiveListening()
            }
        }
    }

    private fun askBackend(question: String, speakAnswer: Boolean) {
        if (handleDeviceCommand(question)) return
        // This branch intentionally has no cloud-AI fallback.
        askOwnNeuralBackend(question, speakAnswer)
    }

    private fun ensureRecognizer(): Boolean {
        // ARION mustaqil rejimida nutqni tanish faqat Android on-device
        // recognizer orqali bajariladi. Oddiy recognizer tarmoqqa murojaat qilishi
        // mumkin, shuning uchun unga yashirincha fallback qilinmaydi.
        if (android.os.Build.VERSION.SDK_INT < 31 ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            status.text = "Oflayn nutqni tanish dvigateli telefonda mavjud emas. ARION internetga yubormaydi."
            Toast.makeText(this, "Oflayn nutq paketi topilmadi. Android qurilmangizda on-device nutq xizmati va o‘zbek tili paketi kerak.", Toast.LENGTH_LONG).show()
            return false
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 702)
            return false
        }
        if (recognizer == null) {
            recognizer = try {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } catch (error: Exception) {
                status.text = "Oflayn nutq xizmatini ishga tushirib bo‘lmadi: ${error.message ?: "noma’lum xato"}"
                return false
            }
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { listening = true; status.text = if (liveMode) "Sizni tinglayapman…" else "Ovoz yozilmoqda…" }
                override fun onBeginningOfSpeech() { status.text = if (liveMode) "Gapiring…" else "Yozilmoqda…" }
                override fun onRmsChanged(rmsdB: Float) { lastRms = rmsdB; orb?.invalidate() }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listening = false; status.text = "Ovoz qayta ishlanmoqda…" }
                override fun onError(error: Int) {
                    listening = false
                    if (!liveMode) {
                        micButton.text = "🎙"
                        input.hint = "Xabar yozing"
                    }
                    if (liveMode && !waitingForAnswer) {
                        if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            status.text = "Ovozni aniqlash xatosi"
                        }
                        if (liveMode) root.postDelayed({ resumeLiveListening() }, 700)
                    } else {
                        status.text = ""
                    }
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    if (!liveMode) {
                        micButton.text = "🎙"
                        input.hint = "Xabar yozing"
                    }
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (phrase.isNotBlank()) {
                        if (liveMode) {
                            updateLiveTranscript(phrase)
                            askBackend(phrase, true)
                        } else {
                            input.setText((input.text.toString() + " " + phrase).trim())
                            input.setSelection(input.text.length)
                            status.text = "Matn tayyor — ↑ tugmasini bosing"
                        }
                    } else if (liveMode) {
                        resumeLiveListening()
                    } else status.text = ""
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (liveMode && !waitingForAnswer) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (partial.isNotBlank()) {
                            // Gapirayotgan paytda matn tanilgan bo'laklar bilan yangilanadi.
                            updateLiveTranscript(partial)
                        }
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        return true
    }

    private fun speechIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private fun startDictation() {
        if (listening) {
            recognizer?.stopListening()
            return
        }
        if (!ensureRecognizer()) return
        liveMode = false
        micButton.text = "■"
        input.hint = "Ovoz yozilmoqda… gapiring"
        status.text = "Ovoz yozilmoqda…"
        try { recognizer?.startListening(speechIntent()) }
        catch (_: Exception) {
            micButton.text = "🎙"
            input.hint = "Xabar yozing"
            status.text = "Mikrofonni ishga tushirib bo‘lmadi"
        }
    }

    private fun openVoiceMode() {
        if (liveMode) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceMode = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 702)
            return
        }
        if (!ensureRecognizer()) return
        liveMode = true
        voicePaused = false
        hideKeyboard()
        input.clearFocus()
        showVoicePanel()
        resumeLiveListening()
    }

    private fun showVoicePanel() {
        // Katta ovozli ekran: chat yashiriladi, markazda to'liq animatsiyali A ko'rinadi.
        scroll.visibility = View.GONE

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // Ovoz animatsiyasi ortidagi to'rtburchak fon olib tashlandi.
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }

        val voiceOrb = OrbView(this).apply {
            minimalMode = false
            contentDescription = "ARION animatsiyali A logotipi — pastga surib kichraytiring"
        }
        var dragStartY = 0f
        voiceOrb.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val movedDown = event.rawY - dragStartY
                    if (movedDown > dp(55)) collapseVoicePanel()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        panel.addView(voiceOrb, LinearLayout.LayoutParams(dp(248), dp(248)).apply {
            gravity = Gravity.CENTER
            bottomMargin = dp(10)
        })

        // Jonli suhbatda tanilgan nutq ovozli ekranning o'zida ko'rinadi.
        liveTranscriptView = TextView(this).apply {
            text = ""
            textSize = 16f
            setTextColor(Color.rgb(35, 35, 35))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minLines = 1
            maxLines = 3
            visibility = View.GONE
        }
        panel.addView(liveTranscriptView, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(2)
            bottomMargin = dp(8)
        })

        panel.addView(TextView(this).apply {
            text = "Gapiring — ARION sizni tinglayapti"
            textSize = 13f
            setTextColor(Color.rgb(65, 80, 100))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))

        voicePanel = panel
        page.addView(panel, 1, LinearLayout.LayoutParams(-1, 0, 1f))

        plusButton.visibility = View.VISIBLE
        micButton.visibility = View.VISIBLE
        micButton.text = "Ⅱ"
        micButton.contentDescription = "Ovozli tinglashni pauza qilish"
        micButton.setOnClickListener {
            if (localTts?.isSpeaking == true) {
                localTts?.stop()
                status.text = "Ovoz to‘xtatildi"
                voicePaused = false
                resumeLiveListening()
            } else if (listening) {
                voicePaused = true
                listening = false
                try { recognizer?.cancel() } catch (_: Exception) {}
                micButton.text = "🎙"
                micButton.contentDescription = "Ovozli tinglashni davom ettirish"
                status.text = "Ovozli tinglash pauzada"
            } else if (!waitingForAnswer) {
                hideKeyboard()
                input.clearFocus()
                voicePaused = false
                resumeLiveListening()
            }
        }
        sendButton.text = if (input.text.toString().isNotBlank()) "↑" else "×"
        sendButton.contentDescription = if (input.text.toString().isNotBlank()) "Yuborish" else "Ovozli suhbatni yopish"
        sendButton.setOnClickListener {
            if (input.text.toString().trim().isNotEmpty()) sendMessage() else closeVoiceMode()
        }
        status.text = "Sizni tinglayapman…"
    }

    // A logotipini pastga surish: jonli ovoz davom etadi, chat va yozish paneli qaytadi.
    private fun collapseVoicePanel() {
        if (!liveMode || collapsedVoiceView != null) return
        voicePanel?.let { page.removeView(it) }
        voicePanel = null
        liveTranscriptView = null
        collapsedVoiceView?.let { page.removeView(it) }
        collapsedVoiceView = null
        scroll.visibility = View.VISIBLE

        val compact = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            contentDescription = "ARION ovozli suhbatini kattalashtirish"
        }
        val smallA = OrbView(this).apply {
            minimalMode = false
            contentDescription = "ARION animatsiyali A — ovozli suhbat davom etmoqda"
        }
        compact.addView(smallA, LinearLayout.LayoutParams(dp(64), dp(64)))
        compact.setOnClickListener { expandVoicePanel() }
        collapsedVoiceView = compact
        page.addView(compact, page.indexOfChild(status) + 1,
            LinearLayout.LayoutParams(-1, dp(72)))
        status.text = "ARION bilan ovozli suhbat davom etmoqda"
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun expandVoicePanel() {
        collapsedVoiceView?.let { page.removeView(it) }
        collapsedVoiceView = null
        if (liveMode) showVoicePanel()
    }

    private fun updateLiveTranscript(text: String) {
        if (text.isBlank()) return
        val voiceText = liveTranscriptView
        if (liveMode && voicePanel != null && voiceText != null) {
            // Ovozli ekran ochiq bo'lsa, tanilgan gap A animatsiyasi ostida ko'rinadi.
            voiceText.text = text
            voiceText.visibility = View.VISIBLE
            return
        }

        // Kichraytirilgan ovozli rejimda matn chat tarixida ko'rsatiladi.
        var bubble = liveTranscriptView
        if (bubble == null || bubble.parent == null) {
            bubble = TextView(this).apply {
                textSize = 16f
                setTextColor(Color.rgb(35, 35, 35))
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setTextIsSelectable(true)
                background = rounded(Color.rgb(240, 240, 240), 20)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                addView(bubble, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.78f).toInt(), -2))
            }
            chat.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) })
            liveTranscriptView = bubble
        }
        bubble.text = text
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun resumeLiveListening() {
        if (!liveMode || voicePaused || waitingForAnswer || listening || isFinishing) return
        if (input.hasFocus()) {
            micButton.text = "🎙"
            micButton.contentDescription = "Ovozli tinglashni davom ettirish"
            status.text = "Matn yozishingiz mumkin — tugatgach mikrofonni bosing"
            return
        }
        if (recognizer == null && !ensureRecognizer()) return
        status.text = "Sizni tinglayapman…"
        voicePaused = false
        micButton.text = "Ⅱ"
        micButton.contentDescription = "Ovozli tinglashni pauza qilish"
        try { recognizer?.startListening(speechIntent()) }
        catch (_: Exception) {
            micButton.text = "🎙"
            micButton.contentDescription = "Ovozli tinglashni davom ettirish"
            status.text = "Mikrofonni qayta yoqish uchun 🎙 bosing"
        }
    }

    // TTS matnidan Markdown belgilarini olib tashlaymiz; ekrandagi javob o‘zgarmaydi.
    private fun speechFriendlyText(text: String): String {
        return text
            .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
            .replace(Regex("""(?m)^\s{0,3}#{1,6}\s*"""), "")
            .replace(Regex("""\*\*(.*?)\*\*"""), "$1")
            .replace(Regex("""__(.*?)__"""), "$1")
            .replace(Regex("""(?m)^\s*[-*+]\s+"""), "")
            .replace(Regex("""(?m)^\s*\d+[.)]\s+"""), "")
            .replace("`", "")
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }
    private fun initLocalSpeech() {
        localTts = TextToSpeech(this) { result ->
            val engine = localTts
            if (result == TextToSpeech.SUCCESS && engine != null) {
                val offlineUzbek = engine.voices?.firstOrNull {
                    it.locale.language == "uz" && !it.isNetworkConnectionRequired
                }
                if (offlineUzbek != null) {
                    engine.voice = offlineUzbek
                    engine.setSpeechRate(1.0f)
                    localTtsReady = true
                } else {
                    localTtsReady = false
                }
            } else {
                localTtsReady = false
            }
        }
        localTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                runOnUiThread { status.text = "ARION gapiryapti…" }
            }
            override fun onDone(utteranceId: String?) {
                runOnUiThread {
                    status.text = ""
                    if (liveMode && !waitingForAnswer) resumeLiveListening()
                }
            }
            @Deprecated("Deprecated by Android")
            override fun onError(utteranceId: String?) {
                onError(utteranceId, TextToSpeech.ERROR)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                runOnUiThread {
                    status.text = "Oflayn o‘zbekcha ovoz paketi ishlamadi."
                    if (liveMode && !waitingForAnswer) resumeLiveListening()
                }
            }
        })
    }

    private fun speak(text: String) {
        val engine = localTts
        if (engine == null || !localTtsReady) {
            status.text = "Telefonda oflayn o‘zbekcha ovoz paketi topilmadi. Ovozli javob uchun Android sozlamalaridan oflayn o‘zbekcha TTS ovozini o‘rnating."
            if (liveMode && !waitingForAnswer) resumeLiveListening()
            return
        }
        val clean = speechFriendlyText(text).take(3500)
        val result = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "arion-local-${System.currentTimeMillis()}")
        if (result == TextToSpeech.ERROR) {
            status.text = "Telefonning oflayn ovoz dvigateli javob bermadi."
        }
    }

    private fun closeVoiceMode() {
        liveMode = false
        voicePaused = false
        listening = false
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { localTts?.stop() } catch (_: Exception) {}

        voicePanel?.let { page.removeView(it) }
        voicePanel = null
        scroll.visibility = View.VISIBLE
        plusButton.visibility = View.VISIBLE
        micButton.visibility = View.VISIBLE
        micButton.text = "🎙"
        micButton.contentDescription = "Ovozli matn kiritish"
        micButton.setOnClickListener { startDictation() }
        sendButton.text = if (input.text.toString().isNotBlank()) "↑" else "≋"
        sendButton.contentDescription = if (input.text.toString().isNotBlank()) "Yuborish" else "Ovozli suhbat"
        sendButton.setOnClickListener {
            if (input.text.toString().trim().isNotEmpty()) sendMessage() else openVoiceMode()
        }
        status.text = ""
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 702 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (pendingVoiceMode) {
                pendingVoiceMode = false
                if (ensureRecognizer()) {
                    liveMode = true
                    voicePaused = false
                    hideKeyboard()
                    showVoicePanel()
                    resumeLiveListening()
                }
            } else if (liveMode) resumeLiveListening() else startDictation()
        } else if (requestCode == 702) {
            Toast.makeText(this, "Ovoz uchun mikrofon ruxsati kerak", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        liveMode = false
        try { recognizer?.destroy() } catch (_: Exception) {}
        try { localTts?.stop(); localTts?.shutdown() } catch (_: Exception) {}
        localTts = null
        localTtsReady = false
        thread(name = "arion-gguf-release") { runCatching { ArionLlamaEngine.close() } }

        super.onDestroy()
    }

    // ARION premium animated A-mark: metallic 3D monogram, energy core and orbital rings.
    private inner class OrbView(context: Context) : View(context) {
        var minimalMode = false
        private var rotation = 0f
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1).toFloat()
            color = Color.rgb(76, 190, 255)
            alpha = 205
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(210, 247, 255)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val unit = minOf(width, height).toFloat()
            if (unit <= 0f) return
            val scale = unit / 100f

            // Live voice mode: A belgisi puls va aylanuvchi halqalarsiz.
            val pulse = if (minimalMode) 1f else
                1f + 0.025f * kotlin.math.sin(Math.toRadians(rotation.toDouble())).toFloat()
            val s = scale * pulse

            // A belgisi atrofidagi ikkita orbital halqa barcha rejimlarda ko'rinadi.
            // Logotip orqasidagi dumaloq fon/yorug'lik olib tashlandi.
            // A belgisi va uning aylanuvchi orbital chiziqlari saqlanadi.

            val orbitRect = android.graphics.RectF(
                cx - unit * 0.47f, cy - unit * 0.19f,
                cx + unit * 0.47f, cy + unit * 0.19f
            )
            val orbitSave = canvas.save()
            canvas.rotate(rotation, cx, cy)
            ringPaint.strokeWidth = maxOf(1f, unit * 0.018f)
            ringPaint.alpha = 125
            canvas.drawOval(orbitRect, ringPaint)
            canvas.rotate(58f, cx, cy)
            ringPaint.alpha = 205
            canvas.drawOval(orbitRect, ringPaint)
            canvas.restoreToCount(orbitSave)

            val markSave = canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(s, s)

            val aPath = Path().apply {
                moveTo(-29f, 32f)
                lineTo(-5f, -30f)
                quadTo(0f, -40f, 5f, -30f)
                lineTo(29f, 32f)
            }
            val barPath = Path().apply {
                moveTo(-17f, 12f)
                quadTo(0f, 7f, 17f, 12f)
            }

            // Dark offset extrusion gives the A a machined, dimensional edge.
            canvas.save()
            canvas.translate(2.4f, 3.2f)
            edgePaint.color = Color.rgb(2, 13, 36)
            edgePaint.strokeWidth = 12.5f
            edgePaint.alpha = 245
            canvas.drawPath(aPath, edgePaint)
            canvas.drawPath(barPath, edgePaint)
            canvas.restore()

            // Main polished titanium face with a cool blue reflection.
            facePaint.shader = android.graphics.LinearGradient(
                -28f, -34f, 28f, 35f,
                intArrayOf(
                    Color.rgb(245, 253, 255),
                    Color.rgb(117, 211, 255),
                    Color.rgb(35, 105, 190),
                    Color.rgb(220, 245, 255)
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            facePaint.strokeWidth = 8.5f
            facePaint.alpha = 255
            canvas.drawPath(aPath, facePaint)
            canvas.drawPath(barPath, facePaint)
            facePaint.shader = null

            // Fine white specular edge.
            facePaint.color = Color.WHITE
            facePaint.alpha = 145
            facePaint.strokeWidth = 1.35f
            canvas.drawPath(aPath, facePaint)
            facePaint.alpha = 95
            canvas.drawPath(barPath, facePaint)

            if (!minimalMode) {
                // Energy core and orbiting particles are reserved for the full app logo.
                val coreRadius = 7.2f + lastRms.coerceIn(0f, 12f) * 0.18f
                glowPaint.shader = android.graphics.RadialGradient(
                    0f, 10f, coreRadius * 2.5f,
                    intArrayOf(Color.WHITE, 0xFF72D8FF.toInt(), 0x003B9DFF.toInt()),
                    floatArrayOf(0f, 0.36f, 1f), android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawCircle(0f, 10f, coreRadius * 2.5f, glowPaint)
                glowPaint.shader = null
                nodePaint.color = Color.WHITE
                canvas.drawCircle(0f, 10f, coreRadius * 0.34f, nodePaint)

                val radians = Math.toRadians((rotation * 1.7f).toDouble())
                val px = kotlin.math.cos(radians).toFloat() * 39f
                val py = kotlin.math.sin(radians).toFloat() * 15f
                nodePaint.color = Color.rgb(150, 231, 255)
                canvas.drawCircle(px, py, 2.5f, nodePaint)
                canvas.drawCircle(-px, -py, 1.7f, nodePaint)
            }

            canvas.restoreToCount(markSave)

            // Orbital halqalar jonli ovoz rejimida ham uzluksiz aylanadi.
            rotation = (rotation + 0.72f + lastRms.coerceIn(0f, 12f) * 0.035f) % 360f
            postInvalidateDelayed(32)
        }
    }
}
