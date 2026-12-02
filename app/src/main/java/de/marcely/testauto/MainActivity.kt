package de.marcely.testauto

import de.marcely.testauto.voice.Assistants
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlin.math.roundToInt

/**
 * Lists every Android Auto-capable app; each can be opened, pinned as a launcher shortcut, or
 * installed as a real stand-alone app. Also holds the car-screen settings and the choice between
 * the AA Spoof module and the real Android Auto, with the installers for both.
 */
class MainActivity : AppCompatActivity() {

    private var apps: List<MediaApp> = emptyList()
    private val main = Handler(Looper.getMainLooper())
    /** Which look for apps is the latest. */
    private var discovery = 0
    private val discoverApps = Runnable { discoverApps() }
    /** Apps are being looked up for a dialog: a second tap must not bring a second one. */
    private var gatheringChoices = false
    private val adapter = AppAdapter()
    /** For trying voice input from the settings, as the car screens listen. */
    private val voiceTest = VoiceInput(this)
    private lateinit var accessCard: View
    private lateinit var aaCard: View
    private lateinit var aaBody: TextView
    private lateinit var aaStatus: TextView
    private lateinit var spoofCard: View
    private lateinit var aaModes: RadioGroup
    private lateinit var emptyText: TextView
    private lateinit var switcherApps: View
    private lateinit var androidAppsSetting: View
    private lateinit var androidAppsButton: View
    private lateinit var nav: BottomNavigationView

    private val pickIcon = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val context = applicationContext
        storeIcon { UniversalApp.usePicture(context, uri) }
    }

    /** Runs [store], which saves a new icon for the universal app, off the main thread. */
    private fun storeIcon(store: () -> Unit) = ArtLoader.background {
        val stored = try { store(); true } catch (_: Exception) { false }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (stored) iconChanged()
            else Toast.makeText(this, R.string.universal_icon_bad_file, Toast.LENGTH_LONG).show()
        }
    }

    private val pickApk = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@registerForActivityResult
        AndroidAutoInstaller.installWithConfirmation(this, uri)
    }

    private val packageReceiver = object : BroadcastReceiver() {
        // An update announces itself several times over.
        override fun onReceive(context: Context, intent: Intent) = refresh(PACKAGE_SETTLE_MS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main_root)) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            // Taken care of here: the navigation bar must not leave room for them a second time.
            WindowInsetsCompat.CONSUMED
        }
        setupPages(savedInstanceState?.getInt(STATE_PAGE) ?: R.id.nav_apps)
        setupUniversal()
        accessCard = findViewById(R.id.access_card)
        aaCard = findViewById(R.id.aa_card)
        aaBody = findViewById(R.id.aa_body)
        aaStatus = findViewById(R.id.aa_status)
        spoofCard = findViewById(R.id.spoof_card)
        aaModes = findViewById(R.id.aa_modes)
        emptyText = findViewById(R.id.empty_text)
        switcherApps = findViewById(R.id.set_switcher_apps)
        androidAppsSetting = findViewById(R.id.set_android_apps)
        androidAppsButton = findViewById(R.id.set_android_apps_choose)
        bindRow(switcherApps, R.drawable.ic_apps, R.string.setting_switcher_choose,
            R.string.setting_switcher_choose_body)
        bindRow(androidAppsButton, R.drawable.ic_apps, R.string.setting_android_apps_choose,
            R.string.setting_android_apps_choose_body)

        val s = CarRail.Settings

        setupThemeSetting()

        // ── Spoof / real Android Auto ──────────────────────────────────────
        refreshAaMode()
        aaModes.setOnCheckedChangeListener { _, id ->
            val mode = if (id == R.id.aa_mode_real) CarRail.Settings.AaMode.REAL else CarRail.Settings.AaMode.SPOOF
            // refreshAaMode() checks the button of the current mode, which must not count as a choice.
            if (mode != s.aaMode(this)) {
                s.setAaMode(this, mode)
                refreshAaMode()
                checkSetup()
            }
        }

        // ── General settings ───────────────────────────────────────────────
        setting(R.id.set_rail, R.drawable.ic_car, R.string.setting_rail_title, R.string.setting_rail_body,
            s.showRail(this)) { s.setShowRail(this, it) }

        setting(R.id.set_popups, R.drawable.ic_reply, R.string.setting_popups_title, R.string.setting_popups_body,
            s.messagePopups(this)) { s.setMessagePopups(this, it) }

        setting(R.id.set_car_icon, R.drawable.ic_car, R.string.setting_car_icon_title, R.string.setting_car_icon_body,
            s.carIconBadge(this)) {
            s.setCarIconBadge(this, it)
            // The pinned shortcuts and the list below carry the badge in their pictures.
            adapter.notifyDataSetChanged()
            refresh()
        }

        // ── App patches ────────────────────────────────────────────────────
        patch(R.id.set_patch_maps_fps, R.drawable.ic_car, R.string.patch_maps_fps_title, R.string.patch_maps_fps_body, CarRail.Settings.Patch.MAPS_FPS)
        patch(R.id.set_patch_fyt_ratio, R.drawable.ic_ui_tabs, R.string.patch_fyt_ratio_title, R.string.patch_fyt_ratio_body, CarRail.Settings.Patch.FYT_ADAPTIVE_RATIO)
        patch(R.id.set_patch_fyt_ui, R.drawable.ic_ui_title, R.string.patch_fyt_ui_title, R.string.patch_fyt_ui_body, CarRail.Settings.Patch.FYT_BIGGER_UI)
        patch(R.id.set_patch_fyt_bt, R.drawable.ic_music_note, R.string.patch_fyt_bt_title, R.string.patch_fyt_bt_body, CarRail.Settings.Patch.FYT_BT_DEVICES)
        // The FYT patches only mean something on a FYT head unit.
        if (!FytMedia.present(this)) {
            for (id in intArrayOf(R.id.set_patch_fyt_ratio, R.id.set_patch_fyt_ui, R.id.set_patch_fyt_bt)) {
                findViewById<View>(id).visibility = View.GONE
            }
        }
        // Brings the module's copy of the choices up to date (it reads them from the system settings).
        AppPatches.publish(this)

        setting(R.id.set_switcher, R.drawable.ic_apps, R.string.setting_switcher_title, R.string.setting_switcher_body,
            s.appSwitcher(this)) {
            s.setAppSwitcher(this, it)
            showSwitcherOptions()
        }

        setting(R.id.set_android_apps, R.drawable.ic_library, R.string.setting_android_apps_title, R.string.setting_android_apps_body,
            s.androidAppsEnabled(this)) {
            s.setAndroidAppsEnabled(this, it)
            showSwitcherOptions()
        }

        setting(R.id.set_templated, R.drawable.ic_music_note, R.string.setting_templated_title, R.string.setting_templated_body,
            s.templatedMedia(this)) {
            s.setTemplatedMedia(this, it)
            refresh()
        }

        // ── UI / Appearance settings ───────────────────────────────────────
        setting(R.id.set_oled, R.drawable.ic_ui_dark, R.string.setting_oled_title, R.string.setting_oled_body,
            s.oled(this)) { s.setOled(this, it) }

        setting(R.id.set_tabs_icons_only, R.drawable.ic_ui_tabs, R.string.setting_tabs_icons_only_title,
            R.string.setting_tabs_icons_only_body, s.tabsIconsOnly(this)) { s.setTabsIconsOnly(this, it) }

        setting(R.id.set_settings_tab, R.drawable.ic_settings, R.string.setting_settings_tab_title,
            R.string.setting_settings_tab_body, s.showSettingsTab(this)) { s.setShowSettingsTab(this, it) }

        setting(R.id.set_show_app_title, R.drawable.ic_ui_title, R.string.setting_show_app_title_title,
            R.string.setting_show_app_title_body, s.showAppTitle(this)) { s.setShowAppTitle(this, it) }

        setting(R.id.set_show_az, R.drawable.ic_search, R.string.setting_show_az_title, R.string.setting_show_az_body,
            s.showAzButton(this)) { s.setShowAzButton(this, it) }

        setupNavigationAppSetting()
        setting(R.id.set_voice_commands, R.drawable.ic_mic, R.string.setting_voice_commands_title,
            R.string.setting_voice_commands_body, s.voiceCommandsToCar(this)) {
            s.setVoiceCommandsToCar(this, it)
            showVoiceAssistants()
            Assistants.prepare(this, report = true)
        }
        setupVoiceAssistantsRow()
        setupSearchModeSetting()
        setupVoiceLanguagesSetting()
        setupVoiceTest()
        setting(R.id.set_voice_style, R.drawable.ic_mic, R.string.setting_voice_style_title,
            R.string.setting_voice_style_body, s.voiceStyle(this)) { s.setVoiceStyle(this, it) }
        setupTabPositionSetting()

        // ── Media player ───────────────────────────────────────────────────
        setupQuickButtonsRow()

        // ── Other UI ───────────────────────────────────────────────────────
        showSwitcherOptions()
        switcherApps.setOnClickListener { chooseSwitcherApps() }
        androidAppsButton.setOnClickListener { chooseAndroidApps() }

        findViewById<Button>(R.id.btn_aa_store).setOnClickListener { AndroidAutoInstaller.openStore(this) }
        findViewById<Button>(R.id.btn_aa_apk).setOnClickListener {
            launchSafely(this) { pickApk.launch(AndroidAutoInstaller.pickIntent()) }
        }
        findViewById<Button>(R.id.btn_aa_spoof).setOnClickListener {
            CarRail.Settings.setAaMode(this, CarRail.Settings.AaMode.SPOOF)
            refreshAaMode()
        }
        findViewById<Button>(R.id.btn_access).setOnClickListener {
            startSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<RecyclerView>(R.id.app_list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
    }

    // ── Toggle setting helper ──────────────────────────────────────────────

    private fun setting(id: Int, icon: Int, title: Int, body: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = findViewById<View>(id)
        bindRow(row, icon, title, body)
        val sw = row.findViewById<SwitchCompat>(R.id.setting_switch)
        // All rows share this id: Android's view state would give every switch the same position
        // after a rotation, and the listener would then save that. The preferences are the state.
        sw.isSaveEnabled = false
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, on -> onChange(on) }
        row.setOnClickListener { sw.toggle() }
    }

    private fun patch(id: Int, icon: Int, title: Int, body: Int, patch: CarRail.Settings.Patch) =
        setting(id, icon, title, body, CarRail.Settings.patchEnabled(this, patch)) {
            CarRail.Settings.setPatchEnabled(this, patch, it)
        }

    // ── Voice assistants ───────────────────────────────────────────────────

    private fun setupVoiceAssistantsRow() {
        val row = findViewById<View>(R.id.set_voice_assistants)
        bindRow(row, R.drawable.ic_apps, R.string.setting_voice_assistants_title, R.string.setting_voice_assistants_body)
        row.setOnClickListener { chooseVoiceAssistants() }
        showVoiceAssistants()
    }

    /** What only matters while assistant commands go to car apps. */
    private fun showVoiceAssistants() {
        val row = findViewById<View>(R.id.set_voice_assistants)
        row.isVisible = CarRail.Settings.voiceCommandsToCar(this)
        row.findViewById<TextView>(R.id.setting_value).text = chosen(CarRail.Settings.addedAssistants(this).size)
    }

    /** The apps that could be added: those not found to be assistants anyway. */
    private fun chooseVoiceAssistants() = choosing({ context ->
        val detected = Assistants.detected(context)
        MediaApp.launchableApps(context).filter { it.packageName !in detected }
    }) { all ->
        val current = CarRail.Settings.addedAssistants(this)
        val checked = BooleanArray(all.size) { all[it].packageName in current }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_voice_assistants_title)
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CarRail.Settings.setAddedAssistants(this, all.filterIndexed { i, _ -> checked[i] }.map { it.packageName }.toSet())
                showVoiceAssistants()
                Assistants.prepare(this, report = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Standard navigation app ────────────────────────────────────────────

    private fun setupNavigationAppSetting() {
        val row = findViewById<View>(R.id.set_navigation_app)
        bindRow(row, R.drawable.ic_car, R.string.setting_navigation_app_title, R.string.setting_navigation_app_body)
        row.setOnClickListener { chooseNavigationApp() }
    }

    private fun refreshNavigationAppRow() {
        findViewById<View>(R.id.set_navigation_app).findViewById<TextView>(R.id.setting_value).text =
            Navigation.standard(this, apps)?.label ?: getString(R.string.navigation_app_ask)
    }

    /** The navigation apps with their icons, and leaving it to the car screen to ask. */
    private fun chooseNavigationApp() = choosing({ Navigation.apps(it) }, ::showNavigationApps)

    private fun showNavigationApps(found: List<MediaApp>) {
        val choices: List<MediaApp?> = listOf(null) + found
        val size = (40 * resources.displayMetrics.density).toInt()
        val list = object : ArrayAdapter<MediaApp?>(this, R.layout.item_pick_app, R.id.pick_label, choices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_pick_app, parent, false)
                val app = choices[position]
                row.findViewById<TextView>(R.id.pick_label).text = app?.label ?: getString(R.string.navigation_app_ask)
                val icon = row.findViewById<ImageView>(R.id.pick_icon)
                icon.visibility = if (app == null) View.INVISIBLE else View.VISIBLE
                if (app != null) ArtLoader.appIcon(icon, app.packageName, size)
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_navigation_app_title)
            .setAdapter(list) { _, i ->
                CarRail.Settings.setNavigationApp(this, choices[i]?.packageName)
                refreshNavigationAppRow()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Voice test ─────────────────────────────────────────────────────────

    private fun setupVoiceTest() {
        val row = findViewById<View>(R.id.set_voice_test)
        bindRow(row, R.drawable.ic_mic, R.string.setting_voice_test_title, R.string.setting_voice_test_body)
        row.findViewById<TextView>(R.id.setting_value).setText(R.string.setting_voice_test_value)
        row.setOnClickListener {
            var heard: String? = null
            val started = voiceTest.start(
                onResult = { heard = it },
                onEnd = { _ ->
                    val text = heard
                    val message = if (text.isNullOrBlank()) getString(R.string.voice_test_nothing)
                    else getString(
                        R.string.voice_test_result, text,
                        voiceTest.lastLanguage?.let { languageName(it) } ?: "?",
                        voiceTest.lastWaitMs.takeIf { it >= 0 }?.let { "%.1f s".format(it / 1000f) } ?: "?",
                    )
                    AlertDialog.Builder(this)
                        .setTitle(R.string.setting_voice_test_title)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                },
                freeForm = true,
            )
            if (!started) Toast.makeText(this, R.string.voice_test_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    // ── Voice languages ────────────────────────────────────────────────────

    private fun setupVoiceLanguagesSetting() {
        val row = findViewById<View>(R.id.set_voice_languages)
        bindRow(row, R.drawable.ic_mic, R.string.setting_voice_languages_title, R.string.setting_voice_languages_body)
        bindVoiceLanguagesValue(row)
        row.setOnClickListener { showVoiceLanguagesDialog(row) }
    }

    private fun languageName(tag: String): String =
        java.util.Locale.forLanguageTag(tag).let { it.getDisplayName(java.util.Locale.getDefault()).replaceFirstChar(Char::uppercase) }

    private fun bindVoiceLanguagesValue(row: View) {
        val chosen = CarRail.Settings.voiceLanguages(this)
        row.findViewById<TextView>(R.id.setting_value).text =
            if (chosen.isEmpty()) getString(R.string.setting_voice_languages_auto)
            else chosen.joinToString(", ") { java.util.Locale.forLanguageTag(it).language.uppercase() }
    }

    /**
     * What Google's recognizer understands. It does not list its online languages (only the
     * offline packs, a handful), so these are the common ones, with the phone's and the chosen.
     */
    private val knownVoiceLanguages = listOf(
        "en-US", "en-GB", "en-AU", "en-CA", "en-IN", "de-DE", "de-AT", "de-CH", "fr-FR", "fr-CA", "fr-CH",
        "es-ES", "es-419", "es-US", "it-IT", "pt-BR", "pt-PT", "nl-NL", "nl-BE", "pl-PL", "cs-CZ", "sk-SK",
        "hu-HU", "ro-RO", "bg-BG", "hr-HR", "sl-SI", "sr-RS", "uk-UA", "ru-RU", "tr-TR", "el-GR", "sv-SE",
        "da-DK", "nb-NO", "fi-FI", "is-IS", "et-EE", "lv-LV", "lt-LT", "ca-ES", "eu-ES", "gl-ES", "ar-SA",
        "he-IL", "fa-IR", "hi-IN", "bn-IN", "ta-IN", "te-IN", "th-TH", "vi-VN", "id-ID", "ms-MY", "fil-PH",
        "zh-CN", "zh-TW", "yue-Hant-HK", "ja-JP", "ko-KR",
    )

    private fun showVoiceLanguagesDialog(row: View) {
        val saved = CarRail.Settings.voiceLanguages(this)
        val phone = android.os.LocaleList.getDefault().let { l -> (0 until l.size()).map { l[it].language } }
        val supported = saved + knownVoiceLanguages
        // The ticked first (as saved), then the phone's languages, then the rest by name.
        val tags = supported.distinct().sortedWith(
            compareBy<String>(
                { saved.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } },
                { java.util.Locale.forLanguageTag(it).language.let { l -> phone.indexOf(l).let { i -> if (i < 0) Int.MAX_VALUE else i } } },
            ).thenBy { languageName(it) },
        )
        // Nothing chosen yet: one variant of each of the phone's languages is ticked.
        val seen = HashSet<String>()
        val checked = BooleanArray(tags.size) { i ->
            val lang = java.util.Locale.forLanguageTag(tags[i]).language
            if (saved.isNotEmpty()) tags[i] in saved else lang in phone && seen.add(lang)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_voice_languages_dialog)
            .setMultiChoiceItems(tags.map(::languageName).toTypedArray(), checked) { _, which, on -> checked[which] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CarRail.Settings.setVoiceLanguages(this, tags.filterIndexed { i, _ -> checked[i] })
                bindVoiceLanguagesValue(row)
            }
            .setNeutralButton(R.string.setting_voice_languages_reset) { _, _ ->
                CarRail.Settings.setVoiceLanguages(this, emptyList())
                bindVoiceLanguagesValue(row)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Search mode dropdown ───────────────────────────────────────────────

    private fun setupSearchModeSetting() {
        val row = findViewById<View>(R.id.set_search_mode)
        bindRow(row, R.drawable.ic_search, R.string.setting_search_mode_title, R.string.setting_search_mode_body)
        bindSearchModeValue(row)
        row.setOnClickListener { showSearchModeDialog(row) }
    }

    private fun bindSearchModeValue(row: View) {
        val labelRes = when (CarRail.Settings.searchMode(this)) {
            CarRail.Settings.SearchMode.TEXT             -> R.string.setting_search_mode_text
            CarRail.Settings.SearchMode.VOICE            -> R.string.setting_search_mode_voice
            CarRail.Settings.SearchMode.VOICE_WHILE_DRIVING -> R.string.setting_search_mode_voice_driving
        }
        row.findViewById<TextView>(R.id.setting_value).setText(labelRes)
    }

    private fun showSearchModeDialog(row: View) {
        val modes = CarRail.Settings.SearchMode.entries.toTypedArray()
        val labels = arrayOf(
            getString(R.string.setting_search_mode_text_desc),
            getString(R.string.setting_search_mode_voice_desc),
            getString(R.string.setting_search_mode_voice_driving_desc),
        )
        val current = CarRail.Settings.searchMode(this).ordinal
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_search_mode_dialog)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                CarRail.Settings.setSearchMode(this, modes[which])
                bindSearchModeValue(row)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Tab position dropdown ──────────────────────────────────────────────

    private fun setupTabPositionSetting() {
        val row = findViewById<View>(R.id.set_tab_position)
        bindRow(row, R.drawable.ic_ui_tabs, R.string.setting_tab_position_title, R.string.setting_tab_position_body)
        bindTabPositionValue(row)
        row.setOnClickListener {
            val positions = CarRail.Settings.TabPosition.entries.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.setting_tab_position_title)
                .setSingleChoiceItems(positions.map { getString(label(it)) }.toTypedArray(),
                    CarRail.Settings.tabPosition(this).ordinal) { dialog, which ->
                    CarRail.Settings.setTabPosition(this, positions[which])
                    bindTabPositionValue(row)
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun bindTabPositionValue(row: View) =
        row.findViewById<TextView>(R.id.setting_value).setText(label(CarRail.Settings.tabPosition(this)))

    private fun label(position: CarRail.Settings.TabPosition) = when (position) {
        CarRail.Settings.TabPosition.BOTTOM -> R.string.setting_tab_position_bottom
        CarRail.Settings.TabPosition.TOP -> R.string.setting_tab_position_top
    }

    // ── Theme dropdown ─────────────────────────────────────────────────────

    private fun setupThemeSetting() {
        val row = findViewById<View>(R.id.set_theme)
        bindRow(row, R.drawable.ic_ui_dark, R.string.setting_theme_title)
        row.findViewById<TextView>(R.id.setting_value).setText(label(CarRail.Settings.appTheme(this)))
        row.setOnClickListener {
            val themes = CarRail.Settings.AppTheme.entries.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.setting_theme_title)
                .setSingleChoiceItems(themes.map { getString(label(it)) }.toTypedArray(),
                    CarRail.Settings.appTheme(this).ordinal) { dialog, which ->
                    dialog.dismiss()
                    row.findViewById<TextView>(R.id.setting_value).setText(label(themes[which]))
                    // Where the colours change, the screen is built again.
                    CarRail.Settings.setAppTheme(this, themes[which])
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun label(theme: CarRail.Settings.AppTheme) = when (theme) {
        CarRail.Settings.AppTheme.SYSTEM -> R.string.setting_theme_system
        CarRail.Settings.AppTheme.LIGHT -> R.string.setting_theme_light
        CarRail.Settings.AppTheme.DARK -> R.string.setting_theme_dark
    }

    // ── Quick buttons ──────────────────────────────────────────────────────

    private fun setupQuickButtonsRow() {
        val row = findViewById<View>(R.id.set_quick_buttons)
        bindRow(row, R.drawable.ic_music_note, R.string.quick_title, R.string.quick_row_body)
        // It leads to a screen of its own, not to a list to choose from.
        row.findViewById<TextView>(R.id.setting_value)
            .setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
        row.setOnClickListener { startActivity(Intent(this, QuickButtonsActivity::class.java)) }
    }

    private fun refreshQuickButtonsRow() {
        val changed = QuickButtons.changedApps(this).size
        findViewById<View>(R.id.set_quick_buttons).findViewById<TextView>(R.id.setting_value).text =
            if (changed == 0) getString(R.string.quick_row_none) else getString(R.string.quick_row_changed, changed)
    }

    // ── App switcher multi-select ──────────────────────────────────────────

    /** Multi-select of the apps the in-car switcher lists. */
    private fun chooseSwitcherApps() = choosing({ MediaApp.discover(it) }, ::showSwitcherApps)

    private fun showSwitcherApps(all: List<MediaApp>) {
        val current = CarRail.Settings.switcherApps(this)
        val checked = BooleanArray(all.size) { current == null || CarRail.Settings.isListed(all[it], current) }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_switcher_dialog)
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ids = all.filterIndexed { i, _ -> checked[i] }.map { it.shortcutId }.toSet()
                CarRail.Settings.setSwitcherApps(this, if (ids.size == all.size) null else ids)
                showSwitcherOptions()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** What only matters with the app switcher on. */
    private fun showSwitcherOptions() {
        val switcher = CarRail.Settings.appSwitcher(this)
        switcherApps.isVisible = switcher
        androidAppsSetting.isVisible = switcher
        androidAppsButton.isVisible = switcher && CarRail.Settings.androidAppsEnabled(this)
        val listed = CarRail.Settings.switcherApps(this)
        switcherApps.findViewById<TextView>(R.id.setting_value).text =
            if (listed == null) getString(R.string.switcher_all_apps) else chosen(listed.size)
        androidAppsButton.findViewById<TextView>(R.id.setting_value).text =
            chosen(CarRail.Settings.androidApps(this).size)
    }

    private fun chosen(count: Int) =
        if (count == 0) getString(R.string.chosen_none) else getString(R.string.chosen_count, count)

    private fun bindRow(row: View, icon: Int, title: Int, body: Int? = null) {
        val picture = row.findViewById<ImageView>(R.id.setting_icon)
        picture.setImageResource(icon)
        picture.isVisible = resources.getBoolean(R.bool.ui_setting_icons)
        val titleView = row.findViewById<TextView>(R.id.setting_title)
        titleView.setText(title)
        val bodyView = row.findViewById<TextView>(R.id.setting_body)
        bodyView.isVisible = body != null
        body?.let(bodyView::setText)
        // Without the icon, the text starts at the row's edge.
        if (!picture.isVisible) ((titleView.parent as View).layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
    }

    // ── Pages ──────────────────────────────────────────────────────────────

    private fun setupPages(selected: Int) {
        nav = findViewById(R.id.nav)
        nav.setOnItemSelectedListener {
            showPage(it.itemId)
            true
        }
        nav.selectedItemId = selected
        showPage(selected)
        // On wide screens (tablets, phones held across) the cards keep a readable width.
        val widest = (680 * resources.displayMetrics.density).toInt()
        val least = resources.getDimensionPixelSize(R.dimen.ui_page_side)
        for (id in intArrayOf(R.id.page_apps_content, R.id.page_settings_content)) {
            findViewById<View>(id).addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
                val side = maxOf(least, (right - left - widest) / 2)
                if (v.paddingLeft != side) v.post { v.setPadding(side, v.paddingTop, side, v.paddingBottom) }
            }
        }
    }

    private fun showPage(id: Int) {
        val settings = id == R.id.nav_settings
        findViewById<View>(R.id.page_apps).isVisible = !settings
        findViewById<View>(R.id.page_settings).isVisible = settings
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, nav.selectedItemId)
    }

    // ── Universal app ──────────────────────────────────────────────────────

    private fun setupUniversal() {
        findViewById<View>(R.id.btn_universal_open).setOnClickListener { if (mayOpenCarApps()) startActivity(UniversalApp.openIntent(this)) }
        findViewById<View>(R.id.universal_icon).setOnClickListener { chooseUniversalIcon() }
        findViewById<View>(R.id.btn_universal_more).setOnClickListener { showUniversalMenu(it) }
    }

    private fun refreshUniversal() {
        findViewById<ImageView>(R.id.universal_icon).setImageBitmap(UniversalApp.icon(this))
    }

    private fun showUniversalMenu(anchor: View) {
        val installed = UniversalApp.isInstalled(this)
        showMenu(anchor,
            R.string.universal_change_icon to { chooseUniversalIcon() },
            (if (UniversalApp.isPinned(this)) R.string.update_home else R.string.add_home) to {
                if (!UniversalApp.requestPin(this)) {
                    Toast.makeText(this, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
                }
            },
            (if (installed) R.string.uninstall_app else R.string.install_app) to {
                if (installed) UniversalApp.uninstall(this) else UniversalApp.install(this)
            },
        )
    }

    private fun showMenu(anchor: View, vararg actions: Pair<Int, () -> Unit>) {
        val menu = PopupMenu(this, anchor, Gravity.END)
        actions.forEachIndexed { i, action -> menu.menu.add(0, i, i, action.first) }
        menu.setOnMenuItemClickListener {
            actions[it.itemId].second()
            true
        }
        menu.show()
    }

    private fun chooseUniversalIcon() {
        val options = mutableListOf<Pair<Int, () -> Unit>>(
            R.string.universal_icon_from_app to { chooseIconApp() },
            R.string.universal_icon_from_file to { launchSafely(this) { pickIcon.launch(arrayOf("image/*")) } },
        )
        if (UniversalApp.hasCustomIcon(this)) options += R.string.universal_icon_default to {
            UniversalApp.resetIcon(this)
            iconChanged()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.universal_change_icon)
            .setItems(options.map { getString(it.first) }.toTypedArray()) { _, i -> options[i].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Every app on the phone with its icon, to take one over. */
    private fun chooseIconApp() = choosing({ MediaApp.launchableApps(it) }, ::showIconApps)

    private fun showIconApps(all: List<MediaApp>) {
        val size = (40 * resources.displayMetrics.density).toInt()
        val list = object : ArrayAdapter<MediaApp>(this, R.layout.item_pick_app, R.id.pick_label, all) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_pick_app, parent, false)
                val app = all[position]
                row.findViewById<TextView>(R.id.pick_label).text = app.label
                ArtLoader.appIcon(row.findViewById<ImageView>(R.id.pick_icon), app.packageName, size)
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.universal_icon_from_app)
            .setAdapter(list) { _, i ->
                AppIdentity.icon(this, all[i].packageName)?.let {
                    val picture = UniversalApp.render(it)
                    val context = applicationContext
                    storeIcon { UniversalApp.save(context, picture) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The home screen shortcut and the installed app follow at once. */
    private fun iconChanged() {
        refreshUniversal()
        UniversalApp.applyIcon(this)
    }

    /** Multi-select of the Android apps to add to the switcher, each with its dpi. */
    private fun chooseAndroidApps() = choosing({ MediaApp.launchableApps(it) }, ::showAndroidApps)

    private fun showAndroidApps(all: List<MediaApp>) {
        val current = CarRail.Settings.androidApps(this)
        val checked = BooleanArray(all.size) { all[it].packageName in current }
        val densities = Array(all.size) { CarRail.Settings.androidAppDensity(this, all[it].packageName) }
        val size = (36 * resources.displayMetrics.density).toInt()
        val list = ListView(this).apply { divider = null }
        list.adapter = object : ArrayAdapter<MediaApp>(this, R.layout.item_android_app, R.id.pick_label, all) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_android_app, parent, false)
                val app = all[position]
                row.findViewById<TextView>(R.id.pick_label).text = app.label
                ArtLoader.appIcon(row.findViewById<ImageView>(R.id.pick_icon), app.packageName, size)
                row.findViewById<CheckBox>(R.id.pick_check).isChecked = checked[position]
                val button = row.findViewById<Button>(R.id.pick_dpi)
                // Only an added app has a dpi to choose, and only one that follows it.
                button.isVisible = checked[position] && !FytMedia.shows(context, app.packageName)
                button.text = densities[position].label(context)
                button.contentDescription = getString(R.string.app_dpi_button, app.label, button.text)
                button.setOnClickListener {
                    chooseDensity(app, densities[position]) {
                        densities[position] = it
                        notifyDataSetChanged()
                    }
                }
                // The row tells screen readers whether its app is added.
                row.stateDescriptionCompat(checked[position])
                return row
            }
        }
        list.setOnItemClickListener { _, _, i, _ ->
            checked[i] = !checked[i]
            (list.adapter as ArrayAdapter<*>).notifyDataSetChanged()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_android_apps_dialog)
            .setView(list)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CarRail.Settings.setAndroidApps(this, all.filterIndexed { i, _ -> checked[i] }.map { it.packageName }.toSet())
                all.forEachIndexed { i, app -> CarRail.Settings.setAndroidAppDensity(this, app.packageName, densities[i]) }
                showSwitcherOptions()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun View.stateDescriptionCompat(checked: Boolean) = ViewCompat.setStateDescription(this,
        getString(if (checked) R.string.state_added else R.string.state_not_added))

    /** One app's dpi: a multiple of the car screen's, or a fixed value. */
    private fun chooseDensity(app: MediaApp, current: AppDensity, onChosen: (AppDensity) -> Unit) {
        val view = layoutInflater.inflate(R.layout.dialog_app_dpi, null)
        val modes = view.findViewById<RadioGroup>(R.id.dpi_modes)
        val multiplierBox = view.findViewById<View>(R.id.dpi_multiplier_box)
        val slider = view.findViewById<SeekBar>(R.id.dpi_multiplier)
        val sliderValue = view.findViewById<TextView>(R.id.dpi_multiplier_value)
        val input = view.findViewById<EditText>(R.id.dpi_fixed)

        fun factor() = AppDensity.MIN_FACTOR + slider.progress * DENSITY_STEP
        slider.max = ((AppDensity.MAX_FACTOR - AppDensity.MIN_FACTOR) / DENSITY_STEP).roundToInt()
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                sliderValue.text = AppDensity.multiplierLabel(factor())
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        val startFactor = (current as? AppDensity.Multiplier)?.factor ?: 1f
        slider.progress = ((startFactor - AppDensity.MIN_FACTOR) / DENSITY_STEP).roundToInt()
        sliderValue.text = AppDensity.multiplierLabel(factor())

        input.hint = getString(R.string.app_dpi_range, AppDensity.MIN_DPI, AppDensity.MAX_DPI)
        // The phone's own density is a sensible start for a fixed one.
        input.setText(((current as? AppDensity.Fixed)?.value ?: resources.displayMetrics.densityDpi).toString())

        fun showMode() {
            val fixed = modes.checkedRadioButtonId == R.id.dpi_mode_fixed
            multiplierBox.isVisible = !fixed
            input.isVisible = fixed
        }
        modes.check(if (current is AppDensity.Fixed) R.id.dpi_mode_fixed else R.id.dpi_mode_multiplier)
        modes.setOnCheckedChangeListener { _, _ -> showMode() }
        showMode()

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.app_dpi_title, app.label))
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.app_dpi_reset) { _, _ -> onChosen(AppDensity.DEFAULT) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Set after showing: an invalid value must keep the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val chosen = if (modes.checkedRadioButtonId == R.id.dpi_mode_fixed) {
                val dpi = input.text.toString().toIntOrNull()
                if (dpi == null || dpi !in AppDensity.MIN_DPI..AppDensity.MAX_DPI) {
                    input.error = getString(R.string.app_dpi_invalid, AppDensity.MIN_DPI, AppDensity.MAX_DPI)
                    return@setOnClickListener
                }
                AppDensity.Fixed(dpi)
            } else AppDensity.Multiplier(factor())
            onChosen(chosen)
            dialog.dismiss()
        }
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────

    override fun onStart() {
        super.onStart()
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            // Android Auto's system stub gets updated in place, which only announces this.
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        refresh()
    }

    override fun onStop() {
        main.removeCallbacks(discoverApps)
        unregisterReceiver(packageReceiver)
        super.onStop()
    }

    /** Also on the way back from the root manager, Vector or an installer. */
    override fun onResume() {
        super.onResume()
        refreshAaMode()
        refreshNavigationAppRow()
        checkSetup()
    }

    private fun refresh(appsDelayMs: Long = 0) {
        main.removeCallbacks(discoverApps)
        main.postDelayed(discoverApps, appsDelayMs)
        val granted = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        accessCard.isVisible = !granted
        refreshAaMode()
        refreshUniversal()
        refreshQuickButtonsRow()
        refreshNavigationAppRow()
    }

    /** Going through every installed app takes long: not on the main thread. */
    private fun discoverApps() {
        val mine = ++discovery
        val context = applicationContext
        ArtLoader.background {
            val found = MediaApp.discover(context)
            runOnUiThread {
                if (mine != discovery || isDestroyed) return@runOnUiThread
                apps = found
                adapter.notifyDataSetChanged()
                emptyText.isVisible = found.isEmpty()
                refreshNavigationAppRow()
            }
            // Draws the pinned apps' icons.
            Shortcuts.sync(context, found)
        }
    }

    /** Runs [gather] off the main thread, then [show] with what it found, if still on screen. */
    private fun <T> choosing(gather: (Context) -> T, show: (T) -> Unit) {
        if (gatheringChoices) return
        gatheringChoices = true
        val context = applicationContext
        ArtLoader.background {
            val found = runCatching { gather(context) }
            runOnUiThread {
                gatheringChoices = false
                if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@runOnUiThread
                show(found.getOrElse {
                    android.util.Log.w("MainActivity", "can't list the apps", it)
                    return@runOnUiThread
                })
            }
        }
    }

    // ── Spoof / real Android Auto ──────────────────────────────────────────

    /** Shows the selected mode and what is still missing for it. */
    private fun refreshAaMode() {
        val real = CarRail.Settings.aaMode(this) == CarRail.Settings.AaMode.REAL
        val radio = if (real) R.id.aa_mode_real else R.id.aa_mode_spoof
        if (aaModes.checkedRadioButtonId != radio) aaModes.check(radio)

        val aaInstalled = AndroidAutoInstaller.isInstalled(this)
        aaCard.isVisible = real && !aaInstalled
        val hidden = !aaInstalled && AndroidAutoInstaller.isHidden(this)
        findViewById<TextView>(R.id.aa_title).setText(if (hidden) R.string.aa_hidden_title else R.string.aa_missing_title)
        aaBody.setText(when {
            hidden -> R.string.aa_hidden_body
            AndroidAutoInstaller.isStubInstalled(this) -> R.string.aa_stub_installed
            else -> R.string.aa_missing_body
        })
        // Installing it again can't fix a hidden one.
        findViewById<View>(R.id.btn_aa_store).isVisible = !hidden
        findViewById<View>(R.id.btn_aa_apk).isVisible = !hidden
        // The real one can't be used while it is hidden; the spoof can.
        findViewById<View>(R.id.btn_aa_spoof).isVisible = hidden

        val module = SpoofModule.state(this)
        aaStatus.isVisible = if (real) aaInstalled else module == SpoofModule.State.READY
        aaStatus.text = if (real) getString(R.string.aa_installed_version, AndroidAutoInstaller.installedVersion(this))
            else getString(R.string.spoof_ready, SpoofModule.installedVersion(this))

        // A module that is missing or inactive is the setup warning's business.
        val outdated = module == SpoofModule.State.OUTDATED
        spoofCard.isVisible = outdated && SystemCheck.last == SystemCheck.State.OK
        if (outdated) {
            findViewById<TextView>(R.id.spoof_title).setText(R.string.spoof_outdated_title)
            findViewById<TextView>(R.id.spoof_body).text = getString(R.string.spoof_outdated,
                SpoofModule.installedVersion(this), SpoofModule.appVersion(this))
            findViewById<Button>(R.id.btn_spoof_action).apply {
                setText(R.string.spoof_update)
                setOnClickListener { SpoofModule.install(this@MainActivity) }
            }
        }
    }

    // ── Root and Vector ────────────────────────────────────────────────────

    private fun checkSetup() = SystemCheck.check(this) { if (!isDestroyed) showSetup(it) }

    /** Warns of what is missing; until it is there, the car apps can't be opened. */
    private fun showSetup(state: SystemCheck.State) {
        val ok = state == SystemCheck.State.OK
        findViewById<View>(R.id.setup_card).isVisible = !ok
        findViewById<View>(R.id.app_list).alpha = if (ok) 1f else 0.4f
        refreshAaMode()
        if (ok) return
        findViewById<TextView>(R.id.setup_title).setText(state.title)
        findViewById<TextView>(R.id.setup_body).setText(state.body)
        val fix = SystemCheck.fix(this, state)
        findViewById<Button>(R.id.btn_setup_fix).apply {
            isVisible = fix != null
            if (fix != null) {
                setText(fix.first)
                setOnClickListener { fix.second() }
            }
        }
        findViewById<Button>(R.id.btn_setup_check).setOnClickListener { checkSetup() }
    }

    /** False, pointing at the warning, while the setup doesn't pass. */
    private fun mayOpenCarApps(): Boolean {
        val state = SystemCheck.last
        if (state == null || state == SystemCheck.State.OK) return true
        Toast.makeText(this, state.title, Toast.LENGTH_SHORT).show()
        findViewById<androidx.core.widget.NestedScrollView>(R.id.page_apps).smoothScrollTo(0, 0)
        return false
    }

    private companion object {
        const val STATE_PAGE = "page"
        const val PACKAGE_SETTLE_MS = 500L
        const val DENSITY_STEP = 0.05f
    }

    // ── App list ───────────────────────────────────────────────────────────

    private fun showAppMenu(anchor: View, app: MediaApp) {
        val installed = CarAppPackages.isInstalled(this, app)
        showMenu(anchor,
            R.string.open to { if (mayOpenCarApps()) startActivity(Shortcuts.launchIntent(this, app)) },
            (if (Shortcuts.isPinned(this, app)) R.string.update_home else R.string.add_home) to {
                if (!Shortcuts.requestPin(this, app)) {
                    Toast.makeText(this, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
                }
            },
            (if (installed) R.string.uninstall_app else R.string.install_app) to {
                if (installed) CarAppPackages.uninstall(this, app) else CarAppPackages.install(this, app)
            },
        )
    }

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.app_icon)
            val label: TextView = v.findViewById(R.id.app_label)
            val pkg: TextView = v.findViewById(R.id.app_package)
            val more: View = v.findViewById(R.id.btn_more)
        }

        override fun getItemCount() = apps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val app = apps[position]
            val ctx = h.itemView.context
            ArtLoader.into(h.icon, "badge:${CarRail.Settings.carIconBadge(ctx)}:${app.shortcutId}") { Shortcuts.badgedIcon(ctx.applicationContext, app) }
            h.label.text = app.label
            h.pkg.text = when {
                app.projection -> ctx.getString(R.string.proj_subtitle)
                app.messaging  -> ctx.getString(R.string.car_app_subtitle, ctx.getString(R.string.messaging))
                app.isCarApp   -> ctx.getString(R.string.car_app_subtitle,
                    app.carAppCategory!!.substringAfterLast('.').lowercase().replaceFirstChar { it.uppercase() })
                app.isNav      -> ctx.getString(R.string.nav_subtitle)
                else           -> app.packageName
            }
            h.itemView.setOnClickListener { if (mayOpenCarApps()) startActivity(Shortcuts.launchIntent(ctx, app)) }
            h.more.setOnClickListener { showAppMenu(it, app) }
        }
    }
}
