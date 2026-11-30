package de.marcely.testauto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Lists every Android Auto-capable app; each can be opened, pinned as a launcher shortcut, or
 * installed as a real stand-alone app. Also holds the car-screen settings and the choice between
 * the AA Spoof module and the real Android Auto, with the installers for both.
 */
class MainActivity : AppCompatActivity() {

    private var apps: List<MediaApp> = emptyList()
    private val adapter = AppAdapter()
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

    private val pickApk = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@registerForActivityResult
        AndroidAutoInstaller.installWithConfirmation(this, uri)
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main_root)) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, 0, i.right, i.bottom)
            insets
        }
        accessCard = findViewById(R.id.access_card)
        aaCard = findViewById(R.id.aa_card)
        aaBody = findViewById(R.id.aa_body)
        aaStatus = findViewById(R.id.aa_status)
        spoofCard = findViewById(R.id.spoof_card)
        aaModes = findViewById(R.id.aa_modes)
        emptyText = findViewById(R.id.empty_text)
        switcherApps = findViewById(R.id.btn_switcher_apps)
        androidAppsSetting = findViewById(R.id.set_android_apps)
        androidAppsButton = findViewById(R.id.btn_android_apps)

        val s = CarRail.Settings

        // ── Spoof / real Android Auto ──────────────────────────────────────
        refreshAaMode()
        aaModes.setOnCheckedChangeListener { _, id ->
            val mode = if (id == R.id.aa_mode_real) CarRail.Settings.AaMode.REAL else CarRail.Settings.AaMode.SPOOF
            // refreshAaMode() checks the button of the current mode, which must not count as a choice.
            if (mode != s.aaMode(this)) {
                s.setAaMode(this, mode)
                refreshAaMode()
            }
        }

        // ── General settings ───────────────────────────────────────────────
        setting(R.id.set_rail, R.string.setting_rail_title, R.string.setting_rail_body,
            s.showRail(this)) { s.setShowRail(this, it) }

        setting(R.id.set_popups, R.string.setting_popups_title, R.string.setting_popups_body,
            s.messagePopups(this)) { s.setMessagePopups(this, it) }

        setting(R.id.set_switcher, R.string.setting_switcher_title, R.string.setting_switcher_body,
            s.appSwitcher(this)) {
            s.setAppSwitcher(this, it)
            showSwitcherOptions()
        }

        setting(R.id.set_android_apps, R.string.setting_android_apps_title, R.string.setting_android_apps_body,
            s.androidAppsEnabled(this)) {
            s.setAndroidAppsEnabled(this, it)
            showSwitcherOptions()
        }

        setting(R.id.set_templated, R.string.setting_templated_title, R.string.setting_templated_body,
            s.templatedMedia(this)) {
            s.setTemplatedMedia(this, it)
            refresh()
        }

        // ── UI / Appearance settings ───────────────────────────────────────
        setting(R.id.set_oled, R.string.setting_oled_title, R.string.setting_oled_body,
            s.oled(this)) { s.setOled(this, it) }

        setting(R.id.set_tabs_icons_only, R.string.setting_tabs_icons_only_title,
            R.string.setting_tabs_icons_only_body, s.tabsIconsOnly(this)) { s.setTabsIconsOnly(this, it) }

        setting(R.id.set_settings_tab, R.string.setting_settings_tab_title,
            R.string.setting_settings_tab_body, s.showSettingsTab(this)) { s.setShowSettingsTab(this, it) }

        setting(R.id.set_show_app_title, R.string.setting_show_app_title_title,
            R.string.setting_show_app_title_body, s.showAppTitle(this)) { s.setShowAppTitle(this, it) }

        setting(R.id.set_show_az, R.string.setting_show_az_title, R.string.setting_show_az_body,
            s.showAzButton(this)) { s.setShowAzButton(this, it) }

        setupSearchModeSetting()
        setupTabPositionSetting()

        // ── Other UI ───────────────────────────────────────────────────────
        showSwitcherOptions()
        switcherApps.setOnClickListener { chooseSwitcherApps() }
        androidAppsButton.setOnClickListener { chooseAndroidApps() }

        findViewById<Button>(R.id.btn_aa_store).setOnClickListener { AndroidAutoInstaller.openStore(this) }
        findViewById<Button>(R.id.btn_aa_apk).setOnClickListener { pickApk.launch(AndroidAutoInstaller.pickIntent()) }
        findViewById<Button>(R.id.btn_access).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<RecyclerView>(R.id.app_list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
    }

    // ── Toggle setting helper ──────────────────────────────────────────────

    private fun setting(id: Int, title: Int, body: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = findViewById<View>(id)
        row.findViewById<TextView>(R.id.setting_title).setText(title)
        row.findViewById<TextView>(R.id.setting_body).setText(body)
        val sw = row.findViewById<SwitchCompat>(R.id.setting_switch)
        // All rows share this id: Android's view state would give every switch the same position
        // after a rotation, and the listener would then save that. The preferences are the state.
        sw.isSaveEnabled = false
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, on -> onChange(on) }
        row.setOnClickListener { sw.toggle() }
    }

    // ── Search mode dropdown ───────────────────────────────────────────────

    private fun setupSearchModeSetting() {
        val row = findViewById<View>(R.id.set_search_mode)
        row.findViewById<TextView>(R.id.setting_title).setText(R.string.setting_search_mode_title)
        row.findViewById<TextView>(R.id.setting_body).setText(R.string.setting_search_mode_body)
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
        row.findViewById<TextView>(R.id.setting_title).setText(R.string.setting_tab_position_title)
        row.findViewById<TextView>(R.id.setting_body).setText(R.string.setting_tab_position_body)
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

    // ── App switcher multi-select ──────────────────────────────────────────

    /** Multi-select of the apps the in-car switcher lists. */
    private fun chooseSwitcherApps() {
        val all = MediaApp.discover(this)
        val current = CarRail.Settings.switcherApps(this)
        val checked = BooleanArray(all.size) { current == null || all[it].shortcutId in current }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_switcher_dialog)
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ids = all.filterIndexed { i, _ -> checked[i] }.map { it.shortcutId }.toSet()
                CarRail.Settings.setSwitcherApps(this, if (ids.size == all.size) null else ids)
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
    }

    /** Multi-select of the Android apps to add to the switcher. */
    private fun chooseAndroidApps() {
        val all = MediaApp.launchableApps(this)
        val current = CarRail.Settings.androidApps(this)
        val checked = BooleanArray(all.size) { all[it].packageName in current }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_android_apps_dialog)
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CarRail.Settings.setAndroidApps(this, all.filterIndexed { i, _ -> checked[i] }.map { it.packageName }.toSet())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────

    override fun onStart() {
        super.onStart()
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        refresh()
    }

    override fun onStop() {
        unregisterReceiver(packageReceiver)
        super.onStop()
    }

    private fun refresh() {
        apps = MediaApp.discover(this)
        val installed = apps
        // Draws the pinned apps' icons.
        ArtLoader.background { Shortcuts.sync(applicationContext, installed) }
        adapter.notifyDataSetChanged()
        emptyText.isVisible = apps.isEmpty()
        val granted = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        accessCard.isVisible = !granted
        refreshAaMode()
    }

    // ── Spoof / real Android Auto ──────────────────────────────────────────

    /** Shows the selected mode and what is still missing for it. */
    private fun refreshAaMode() {
        val real = CarRail.Settings.aaMode(this) == CarRail.Settings.AaMode.REAL
        val radio = if (real) R.id.aa_mode_real else R.id.aa_mode_spoof
        if (aaModes.checkedRadioButtonId != radio) aaModes.check(radio)

        val aaInstalled = AndroidAutoInstaller.isInstalled(this)
        aaCard.isVisible = real && !aaInstalled
        aaBody.setText(if (AndroidAutoInstaller.isStubInstalled(this)) R.string.aa_stub_installed else R.string.aa_missing_body)

        val module = SpoofModule.state(this)
        aaStatus.isVisible = if (real) aaInstalled else module == SpoofModule.State.READY
        aaStatus.text = if (real) getString(R.string.aa_installed_version, AndroidAutoInstaller.installedVersion(this))
            else getString(R.string.spoof_ready, SpoofModule.installedVersion(this))

        // The real Android Auto doesn't require the module, but an installed one must fit this app.
        spoofCard.isVisible = if (real) module == SpoofModule.State.OUTDATED else module != SpoofModule.State.READY
        val restart = findViewById<Button>(R.id.btn_spoof_restart)
        restart.isVisible = module == SpoofModule.State.INACTIVE
        restart.setOnClickListener { SpoofModule.restartApp(this) }
        when (module) {
            SpoofModule.State.NOT_INSTALLED -> bindSpoofCard(R.string.spoof_missing_title,
                getString(R.string.spoof_missing), R.string.spoof_install) { SpoofModule.install(this) }
            SpoofModule.State.OUTDATED -> bindSpoofCard(R.string.spoof_outdated_title,
                getString(R.string.spoof_outdated, SpoofModule.installedVersion(this), SpoofModule.appVersion(this)),
                R.string.spoof_update) { SpoofModule.install(this) }
            SpoofModule.State.INACTIVE -> bindSpoofCard(R.string.spoof_inactive_title,
                getString(R.string.spoof_inactive), R.string.spoof_activate) { SpoofModule.activate(this) }
            SpoofModule.State.READY -> {}
        }
    }

    private fun bindSpoofCard(title: Int, body: String, action: Int, onAction: () -> Unit) {
        findViewById<TextView>(R.id.spoof_title).setText(title)
        findViewById<TextView>(R.id.spoof_body).text = body
        findViewById<Button>(R.id.btn_spoof_action).apply {
            setText(action)
            setOnClickListener { onAction() }
        }
    }

    // ── App list ───────────────────────────────────────────────────────────

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.app_icon)
            val label: TextView = v.findViewById(R.id.app_label)
            val pkg: TextView = v.findViewById(R.id.app_package)
            val open: Button = v.findViewById(R.id.btn_open)
            val pin: Button = v.findViewById(R.id.btn_pin)
            val install: Button = v.findViewById(R.id.btn_install)
        }

        override fun getItemCount() = apps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val app = apps[position]
            val ctx = h.itemView.context
            ArtLoader.into(h.icon, "badge:${app.shortcutId}") { Shortcuts.badgedIcon(ctx.applicationContext, app) }
            h.label.text = app.label
            h.pkg.text = when {
                app.projection -> ctx.getString(R.string.proj_subtitle)
                app.messaging  -> ctx.getString(R.string.car_app_subtitle, ctx.getString(R.string.messaging))
                app.isCarApp   -> ctx.getString(R.string.car_app_subtitle,
                    app.carAppCategory!!.substringAfterLast('.').lowercase().replaceFirstChar { it.uppercase() })
                app.isNav      -> ctx.getString(R.string.nav_subtitle)
                else           -> app.packageName
            }
            val pinned = Shortcuts.isPinned(ctx, app)
            h.pin.setText(if (pinned) R.string.update_home else R.string.add_home)
            h.open.setOnClickListener { startActivity(Shortcuts.launchIntent(ctx, app)) }
            h.pin.setOnClickListener {
                if (!Shortcuts.requestPin(ctx, app)) {
                    Toast.makeText(ctx, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
                }
                notifyItemChanged(h.bindingAdapterPosition)
            }
            val installed = CarAppPackages.isInstalled(ctx, app)
            h.install.setText(if (installed) R.string.uninstall_app else R.string.install_app)
            h.install.setOnClickListener {
                if (installed) CarAppPackages.uninstall(this@MainActivity, app)
                else CarAppPackages.install(this@MainActivity, app)
            }
        }
    }
}
