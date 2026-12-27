package app.pikacord.manager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    // Home / pipeline
    private lateinit var tvStateTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvVersion: TextView
    private lateinit var btnInstall: MaterialButton
    private lateinit var btnReinstall: MaterialButton
    private lateinit var pbProgress: LinearProgressIndicator
    private lateinit var dotStatus: View
    private lateinit var cardUpdate: MaterialCardView
    private lateinit var tvUpdateTitle: TextView
    private lateinit var tvUpdateBody: TextView
    private lateinit var btnUpdate: MaterialButton
    private lateinit var btnHeaderUpdate: MaterialButton
    private lateinit var tvPikacordBundle: TextView
    private lateinit var tvIconNote: TextView
    private lateinit var btnIconApply: MaterialButton
    private lateinit var llIconOptions: LinearLayout

    // Tabs
    private lateinit var tabHome: MaterialButton
    private lateinit var tabPlugins: MaterialButton
    private lateinit var tabSettings: MaterialButton
    private lateinit var tabLog: MaterialButton
    private lateinit var svHome: View
    private lateinit var svPlugins: View
    private lateinit var svSettings: View
    private lateinit var svLog: View

    // Plugins tab
    private lateinit var tvPluginsSync: TextView
    private lateinit var btnPluginsAccess: MaterialButton
    private lateinit var etPluginUrl: EditText
    private lateinit var btnPluginInstall: MaterialButton
    private lateinit var tvPluginMessage: TextView
    private lateinit var llPlugins: LinearLayout
    private lateinit var tvPluginsEmpty: TextView

    // Settings tab
    private lateinit var tvSettingsSync: TextView
    private lateinit var btnSettingsAccess: MaterialButton
    private lateinit var swDev: SwitchMaterial
    private lateinit var swDiscordDev: SwitchMaterial
    private lateinit var swSafe: SwitchMaterial
    private lateinit var swEval: SwitchMaterial
    private lateinit var etDebuggerUrl: EditText
    private lateinit var swCustomUrl: SwitchMaterial
    private lateinit var etCustomUrl: EditText
    private lateinit var swRdt: SwitchMaterial
    private lateinit var btnSettingsSave: MaterialButton
    private lateinit var tvSettingsMessage: TextView

    // Log tab
    private lateinit var tvLog: TextView

    private var versionName: String = "?"
    private var primaryAction: () -> Unit = {}
    private var updateInfo: UpdateChecker.Update? = null
    private var updateBusy = false
    private var pipelineBusy = false
    private var pikacordPatched = false

    // Bridge state
    private var chosenIcon: PikacordIcon = PikacordIcon.Discord
    private val iconViews = LinkedHashMap<PikacordIcon, Pair<ImageView, TextView>>()
    private var settingsDirty = false
    private var loadingSettings = false
    private var pluginSig = ""
    private var lastCommandId: String? = null
    private var lastLog = ""
    private var currentTab = 0

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startInstallService() }

    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* poll picks it up */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStateTitle = findViewById(R.id.tv_state_title)
        tvStatus = findViewById(R.id.tv_status)
        tvVersion = findViewById(R.id.tv_version)
        btnInstall = findViewById(R.id.btn_install)
        btnReinstall = findViewById(R.id.btn_reinstall)
        pbProgress = findViewById(R.id.pb_progress)
        dotStatus = findViewById(R.id.dot_status)
        cardUpdate = findViewById(R.id.card_update)
        tvUpdateTitle = findViewById(R.id.tv_update_title)
        tvUpdateBody = findViewById(R.id.tv_update_body)
        btnUpdate = findViewById(R.id.btn_update)
        btnHeaderUpdate = findViewById(R.id.btn_header_update)
        tvPikacordBundle = findViewById(R.id.tv_pikacord_bundle)
        tvIconNote = findViewById(R.id.tv_icon_note)
        btnIconApply = findViewById(R.id.btn_icon_apply)
        llIconOptions = findViewById(R.id.ll_icon_options)

        tabHome = findViewById(R.id.tab_home)
        tabPlugins = findViewById(R.id.tab_plugins)
        tabSettings = findViewById(R.id.tab_settings)
        tabLog = findViewById(R.id.tab_log)
        svHome = findViewById(R.id.sv_home)
        svPlugins = findViewById(R.id.sv_plugins)
        svSettings = findViewById(R.id.sv_settings)
        svLog = findViewById(R.id.sv_log)

        tvPluginsSync = findViewById(R.id.tv_plugins_sync)
        btnPluginsAccess = findViewById(R.id.btn_plugins_access)
        etPluginUrl = findViewById(R.id.et_plugin_url)
        btnPluginInstall = findViewById(R.id.btn_plugin_install)
        tvPluginMessage = findViewById(R.id.tv_plugin_message)
        llPlugins = findViewById(R.id.ll_plugins)
        tvPluginsEmpty = findViewById(R.id.tv_plugins_empty)

        tvSettingsSync = findViewById(R.id.tv_settings_sync)
        btnSettingsAccess = findViewById(R.id.btn_settings_access)
        swDev = findViewById(R.id.sw_dev)
        swDiscordDev = findViewById(R.id.sw_discord_dev)
        swSafe = findViewById(R.id.sw_safe)
        swEval = findViewById(R.id.sw_eval)
        etDebuggerUrl = findViewById(R.id.et_debugger_url)
        swCustomUrl = findViewById(R.id.sw_custom_url)
        etCustomUrl = findViewById(R.id.et_custom_url)
        swRdt = findViewById(R.id.sw_rdt)
        btnSettingsSave = findViewById(R.id.btn_settings_save)
        tvSettingsMessage = findViewById(R.id.tv_settings_message)

        tvLog = findViewById(R.id.tv_log)

        versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"
        tvVersion.text = getString(R.string.header_version, versionName)

        tabHome.setOnClickListener { selectTab(0) }
        tabPlugins.setOnClickListener { selectTab(1) }
        tabSettings.setOnClickListener { selectTab(2) }
        tabLog.setOnClickListener { selectTab(3) }
        selectTab(0)

        btnInstall.setOnClickListener { primaryAction() }
        btnReinstall.setOnClickListener { startFlow() }
        btnUpdate.setOnClickListener { startUpdate() }
        btnHeaderUpdate.setOnClickListener { startUpdate() }
        btnIconApply.setOnClickListener { startFlow() }
        btnPluginsAccess.setOnClickListener { requestAccess() }
        btnSettingsAccess.setOnClickListener { requestAccess() }
        btnSettingsSave.setOnClickListener { saveSettings() }
        btnPluginInstall.setOnClickListener { installVendettaFromField() }
        findViewById<MaterialCardView>(R.id.card_source).setOnClickListener { openSource() }

        buildIconOptions()
        wireSettings()

        lifecycleScope.launch {
            pikacordPatched = withContext(Dispatchers.IO) {
                runCatching { InstalledDiscord.fromPackage(this@MainActivity)?.patched == true }.getOrDefault(false)
            }
            renderIconNote()
        }

        // State lives in Pipeline + InstallService, so the UI just renders it (also after rotation/return).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Pipeline.state.collect { render(it) }
            }
        }

        // Bridge polling: Pikacord state + log refresh every 2 seconds while visible.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refreshBridgeNow()
                    delay(2000)
                }
            }
        }

        // Quiet background check: only surfaces a card when a newer manager exists.
        lifecycleScope.launch {
            when (val result = UpdateChecker.check(versionName)) {
                is UpdateChecker.CheckResult.UpdateVal -> showUpdate(result.update)
                is UpdateChecker.CheckResult.NoUpdate -> { /* silently up-to-date */ }
                is UpdateChecker.CheckResult.Error -> {
                    android.util.Log.w("PikacordManager", "Update check failed: ${result.message}")
                }
            }
        }
    }

    // ---- tabs -------------------------------------------------------------

    private fun selectTab(index: Int) {
        currentTab = index
        val views = listOf(svHome, svPlugins, svSettings, svLog)
        val buttons = listOf(tabHome, tabPlugins, tabSettings, tabLog)
        for (i in views.indices) {
            val selected = i == index
            views[i].visibility = if (selected) View.VISIBLE else View.GONE
            buttons[i].backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (selected) R.color.pikacord_yellow else R.color.surface)
            )
            buttons[i].setTextColor(ContextCompat.getColor(this, if (selected) R.color.pikacord_ink else R.color.text_muted))
        }
    }

    // ---- bridge -----------------------------------------------------------

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            }.isSuccess
            if (!ok) runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private suspend fun refreshBridgeNow() {
        if (!Bridge.hasAccess(this)) {
            renderNoAccess()
            return
        }
        val (state, log) = withContext(Dispatchers.IO) {
            Pair(Bridge.readState(), Bridge.readLogTail(160))
        }
        renderBridge(state, log)
    }

    private fun renderNoAccess() {
        btnPluginsAccess.visibility = View.VISIBLE
        btnSettingsAccess.visibility = View.VISIBLE
        tvPluginsSync.text = getString(R.string.bridge_no_access)
        tvSettingsSync.text = getString(R.string.bridge_no_access)
        tvPikacordBundle.text = getString(R.string.home_bridge_unavailable)
    }

    private fun renderBridge(state: Bridge.State?, log: String) {
        btnPluginsAccess.visibility = View.GONE
        btnSettingsAccess.visibility = View.GONE

        val pending = lastCommandId != null && (state == null || state.appliedCommandId != lastCommandId)
        val syncText = if (state == null) {
            getString(R.string.home_bridge_waiting)
        } else {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(state.updatedAt))
            val base = getString(R.string.bridge_synced, state.bundle.ifBlank { "?" }, time)
            if (pending) base + " · " + getString(R.string.bridge_applying) else base
        }
        tvPluginsSync.text = syncText
        tvSettingsSync.text = syncText

        tvPikacordBundle.text = if (state == null) {
            getString(R.string.home_bridge_waiting)
        } else {
            getString(
                R.string.home_bridge_status,
                state.bundle.ifBlank { "?" },
                state.plugins.count { it.enabled },
                state.plugins.size,
            )
        }

        val errors = state?.errors?.takeIf { it.isNotEmpty() }?.joinToString(" · ")

        // Plugins message line
        if (errors != null) {
            tvPluginMessage.text = getString(R.string.bridge_errors, errors)
            tvPluginMessage.visibility = View.VISIBLE
        } else if (pending) {
            tvPluginMessage.text = getString(R.string.bridge_applying)
            tvPluginMessage.visibility = View.VISIBLE
        } else {
            tvPluginMessage.visibility = View.GONE
        }

        // Settings message line
        when {
            errors != null -> tvSettingsMessage.text = getString(R.string.bridge_errors, errors)
            settingsDirty -> tvSettingsMessage.text = getString(R.string.settings_unsaved)
            pending -> tvSettingsMessage.text = getString(R.string.bridge_applying)
            lastCommandId != null -> tvSettingsMessage.text = getString(R.string.bridge_applied)
        }

        if (state != null && !settingsDirty) applyStateSettings(state.settings)

        if (state != null) {
            val sig = state.plugins.joinToString("|") {
                "${it.kind}:${it.id}:${it.enabled}:${it.installed}:${it.name}|${it.description}"
            }
            if (sig != pluginSig) {
                pluginSig = sig
                rebuildPluginList(state.plugins)
            }
        } else if (pluginSig != "empty") {
            pluginSig = "empty"
            rebuildPluginList(emptyList())
        }

        if (log != lastLog) {
            lastLog = log
            tvLog.text = if (log.isBlank()) getString(R.string.log_empty) else log
        }

        renderIconNote()
    }

    private fun rebuildPluginList(plugins: List<Bridge.PluginInfo>) {
        llPlugins.removeAllViews()
        for (p in plugins) {
            val row = layoutInflater.inflate(R.layout.item_plugin, llPlugins, false)
            row.findViewById<TextView>(R.id.tv_plugin_name).text = p.name

            val meta = buildString {
                append(if (p.kind == "bunny") getString(R.string.plugin_kind_bunny) else getString(R.string.plugin_kind_vendetta))
                if (p.authors.isNotBlank()) append(" · ").append(p.authors)
                if (!p.installed) append(" · ").append(getString(R.string.plugin_not_installed))
            }
            row.findViewById<TextView>(R.id.tv_plugin_meta).text = meta

            val desc = row.findViewById<TextView>(R.id.tv_plugin_desc)
            desc.text = p.description
            desc.visibility = if (p.description.isBlank()) View.GONE else View.VISIBLE

            val sw = row.findViewById<SwitchMaterial>(R.id.sw_plugin)
            sw.isChecked = p.enabled
            sw.isEnabled = p.installed
            sw.setOnCheckedChangeListener { _, checked -> sendPluginCommand { Bridge.setPluginEnabled(p, checked) } }

            val btnUpdate = row.findViewById<MaterialButton>(R.id.btn_plugin_update)
            val btnRemove = row.findViewById<MaterialButton>(R.id.btn_plugin_remove)
            btnUpdate.setOnClickListener { sendPluginCommand { Bridge.updatePlugin(p) } }
            if (p.kind == "bunny" && !p.installed) {
                btnUpdate.visibility = View.GONE
                btnRemove.text = getString(R.string.plugin_install)
                btnRemove.setOnClickListener { sendPluginCommand { Bridge.installBunny(p) } }
            } else {
                btnUpdate.visibility = View.VISIBLE
                btnRemove.text = if (p.kind == "bunny") getString(R.string.plugin_uninstall) else getString(R.string.plugin_remove)
                btnRemove.setOnClickListener { sendPluginCommand { Bridge.removePlugin(p) } }
            }
            llPlugins.addView(row)
        }
        tvPluginsEmpty.visibility = if (plugins.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun sendPluginCommand(block: () -> String?) {
        if (!Bridge.hasAccess(this)) {
            requestAccess()
            return
        }
        lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) { block() }
            if (id == null) {
                Toast.makeText(this@MainActivity, R.string.bridge_write_failed, Toast.LENGTH_SHORT).show()
            } else {
                lastCommandId = id
                tvPluginMessage.text = getString(R.string.bridge_applying)
                tvPluginMessage.visibility = View.VISIBLE
            }
        }
    }

    private fun installVendettaFromField() {
        val url = etPluginUrl.text.toString().trim()
        if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) {
            tvPluginMessage.text = getString(R.string.plugins_url_invalid)
            tvPluginMessage.visibility = View.VISIBLE
            return
        }
        sendPluginCommand { Bridge.installVendetta(url) }
        etPluginUrl.setText("")
    }

    // ---- icon picker ------------------------------------------------------

    private fun buildIconOptions() {
        llIconOptions.removeAllViews()
        iconViews.clear()
        chosenIcon = PikacordIcon.chosen(this)
        for (icon in PikacordIcon.entries) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true
                setPadding(0, dp(6), 0, dp(6))
            }
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setImageDrawable(iconPreview(icon))
            }
            val label = TextView(this).apply {
                text = getString(icon.labelRes)
                textSize = 11.5f
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
            item.addView(img)
            item.addView(label)
            item.setOnClickListener { chooseIcon(icon) }
            llIconOptions.addView(item)
            iconViews[icon] = Pair(img, label)
        }
        renderIconSelection()
    }

    private fun iconPreview(icon: PikacordIcon): Drawable? = when (icon) {
        PikacordIcon.Discord -> runCatching { packageManager.getApplicationIcon(INSTALLED_PACKAGE) }.getOrNull()
            ?: ContextCompat.getDrawable(this, R.drawable.ic_launcher_foreground)
        PikacordIcon.Yellow -> ContextCompat.getDrawable(this, R.drawable.pikacord_icon_yellow)
        PikacordIcon.Neon -> ContextCompat.getDrawable(this, R.drawable.pikacord_icon_neon)
        PikacordIcon.Paper -> ContextCompat.getDrawable(this, R.drawable.pikacord_icon_paper)
    }

    private fun renderIconSelection() {
        for ((icon, views) in iconViews) {
            val selected = icon == chosenIcon
            views.first.alpha = if (selected) 1f else 0.5f
            views.second.setTextColor(ContextCompat.getColor(this, if (selected) R.color.pikacord_yellow else R.color.text_muted))
            views.second.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun chooseIcon(icon: PikacordIcon) {
        if (chosenIcon == icon) return
        chosenIcon = icon
        PikacordIcon.setChosen(this, icon)
        renderIconSelection()
        renderIconNote()
    }

    private fun renderIconNote() {
        val applied = PikacordIcon.applied(this)
        val dirty = chosenIcon != applied
        tvIconNote.text = when {
            !dirty -> getString(R.string.pikacord_icon_note_applied)
            pikacordPatched -> getString(R.string.pikacord_icon_note_apply)
            else -> getString(R.string.pikacord_icon_note_first)
        }
        btnIconApply.visibility = if (dirty && pikacordPatched && !pipelineBusy) View.VISIBLE else View.GONE
    }

    // ---- settings tab -----------------------------------------------------

    private fun wireSettings() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!loadingSettings) markSettingsDirty()
            }
        }
        etDebuggerUrl.addTextChangedListener(watcher)
        etCustomUrl.addTextChangedListener(watcher)

        swDev.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
        swDiscordDev.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
        swSafe.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
        swEval.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
        swCustomUrl.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
        swRdt.setOnCheckedChangeListener { _, _ -> if (!loadingSettings) markSettingsDirty() }
    }

    private fun markSettingsDirty() {
        if (!settingsDirty) {
            settingsDirty = true
            tvSettingsMessage.text = getString(R.string.settings_unsaved)
        }
    }

    private fun applyStateSettings(s: JSONObject) {
        loadingSettings = true
        try {
            swDev.isChecked = s.optBoolean("developerSettings", swDev.isChecked)
            swDiscordDev.isChecked = s.optBoolean("enableDiscordDeveloperSettings", swDiscordDev.isChecked)
            swSafe.isChecked = s.optBoolean("safeModeEnabled", swSafe.isChecked)
            swEval.isChecked = s.optBoolean("enableEvalCommand", swEval.isChecked)
            swCustomUrl.isChecked = s.optBoolean("customLoadUrlEnabled", swCustomUrl.isChecked)
            swRdt.isChecked = s.optBoolean("loadReactDevTools", swRdt.isChecked)
            if (!etDebuggerUrl.hasFocus()) {
                val url = s.optString("debuggerUrl", "")
                if (etDebuggerUrl.text.toString() != url) etDebuggerUrl.setText(url)
            }
            if (!etCustomUrl.hasFocus()) {
                val url = s.optString("customLoadUrl", "")
                if (etCustomUrl.text.toString() != url) etCustomUrl.setText(url)
            }
        } finally {
            loadingSettings = false
        }
    }

    private fun collectSettings(): JSONObject = JSONObject()
        .put("developerSettings", swDev.isChecked)
        .put("enableDiscordDeveloperSettings", swDiscordDev.isChecked)
        .put("enableEvalCommand", swEval.isChecked)
        .put("debuggerUrl", etDebuggerUrl.text.toString().trim())
        .put("safeModeEnabled", swSafe.isChecked)
        .put("customLoadUrlEnabled", swCustomUrl.isChecked)
        .put("customLoadUrl", etCustomUrl.text.toString().trim())
        .put("loadReactDevTools", swRdt.isChecked)

    private fun saveSettings() {
        if (!Bridge.hasAccess(this)) {
            requestAccess()
            return
        }
        val payload = collectSettings()
        lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) { Bridge.sendSettings(payload) }
            if (id == null) {
                Toast.makeText(this@MainActivity, R.string.bridge_write_failed, Toast.LENGTH_SHORT).show()
            } else {
                settingsDirty = false
                lastCommandId = id
                tvSettingsMessage.text = getString(R.string.bridge_applying)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---- update card ------------------------------------------------------

    private fun showUpdate(update: UpdateChecker.Update) {
        updateInfo = update
        tvUpdateTitle.text = getString(R.string.update_title, update.version)
        tvUpdateBody.text = getString(R.string.update_body, versionName)
        cardUpdate.visibility = View.VISIBLE
        btnHeaderUpdate.visibility = View.VISIBLE
        btnUpdate.isEnabled = !updateBusy
        btnHeaderUpdate.isEnabled = !updateBusy && !pipelineBusy
    }

    private fun startUpdate() {
        if (updateBusy || updateInfo == null) return
        if (!ApkInstaller.canInstallPackages(this)) {
            tvUpdateBody.text = getString(R.string.status_need_permission)
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }
        updateBusy = true
        btnUpdate.isEnabled = false
        btnHeaderUpdate.isEnabled = false
        tvUpdateBody.text = getString(R.string.update_downloading)
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    val dest = File(cacheDir, "pikacord-manager-update.apk")
                    if (dest.exists()) dest.delete()
                    Downloader.download(UpdateChecker.APK_URL, dest)
                    dest
                }
                tvUpdateBody.text = getString(R.string.update_installing)
                ApkInstaller.resultListener = ::onUpdateInstallEvent
                ApkInstaller.install(this@MainActivity, listOf(apk))
            } catch (e: Exception) {
                updateBusy = false
                ApkInstaller.resultListener = null
                btnUpdate.isEnabled = true
                btnHeaderUpdate.isEnabled = !pipelineBusy
                tvUpdateBody.text = getString(R.string.update_failed, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun onUpdateInstallEvent(event: InstallEvent) {
        when (event) {
            is InstallEvent.NeedConfirm -> runCatching { startActivity(event.intent) }
            InstallEvent.Success -> {
                updateBusy = false
                ApkInstaller.resultListener = null
                tvUpdateBody.text = getString(R.string.update_done)
                btnUpdate.visibility = View.GONE
                btnHeaderUpdate.visibility = View.GONE
            }
            is InstallEvent.Failure -> {
                updateBusy = false
                btnUpdate.isEnabled = true
                btnHeaderUpdate.isEnabled = !pipelineBusy
                tvUpdateBody.text = getString(R.string.update_failed, event.message)
            }
        }
    }

    private fun openSource() {
        val url = UpdateChecker.REPO_URL
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, url, Toast.LENGTH_LONG).show() }
    }

    private fun openPikacord() {
        val intent = packageManager.getLaunchIntentForPackage(INSTALLED_PACKAGE)
        if (intent == null) {
            Pipeline.set(PipelineState.Failed(getString(R.string.open_failed)))
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { Pipeline.set(PipelineState.Failed(getString(R.string.open_failed))) }
    }

    private fun startFlow() {
        val state = Pipeline.state.value
        if (state is PipelineState.Running || state is PipelineState.AwaitingConfirm) return
        if (!ApkInstaller.canInstallPackages(this)) {
            Pipeline.set(PipelineState.Failed(getString(R.string.status_need_permission)))
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }
        // Ask once on Android 13+ so progress is visible in the notification shade; the work runs either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startInstallService()
    }

    private fun startInstallService() {
        val state = Pipeline.state.value
        if (state is PipelineState.Running || state is PipelineState.AwaitingConfirm) return
        Pipeline.set(PipelineState.Running(getString(R.string.status_starting), null))
        ContextCompat.startForegroundService(
            this,
            Intent(this, InstallService::class.java).setAction(InstallService.ACTION_RUN)
        )
    }

    private fun render(state: PipelineState) {
        pipelineBusy = state is PipelineState.Running || state is PipelineState.AwaitingConfirm
        btnHeaderUpdate.isEnabled = !pipelineBusy && !updateBusy
        if (updateInfo != null && !updateBusy) btnUpdate.isEnabled = !pipelineBusy

        when (state) {
            PipelineState.Idle -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_idle_title)
                tvStatus.text = getString(R.string.status_idle)
                primaryAction = { startFlow() }
                btnInstall.text = getString(R.string.action_install)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Running -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_running_title)
                tvStatus.text = state.stage
                primaryAction = {}
                btnInstall.text = getString(R.string.action_working)
                btnInstall.isEnabled = false
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.VISIBLE
                val pct = state.progress
                if (pct == null) {
                    pbProgress.isIndeterminate = true
                } else {
                    pbProgress.isIndeterminate = false
                    pbProgress.setProgressCompat(pct.coerceIn(0, 100), true)
                }
            }
            is PipelineState.AwaitingConfirm -> {
                paintDot(R.color.pikacord_yellow)
                tvStateTitle.text = getString(R.string.state_confirm_title)
                tvStatus.text = getString(R.string.status_confirm)
                primaryAction = {}
                btnInstall.text = getString(R.string.action_confirm_wait)
                btnInstall.isEnabled = false
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
                if (Pipeline.consumeConfirmForActivity()) {
                    runCatching { startActivity(state.confirmIntent) }
                }
            }
            is PipelineState.Installed -> {
                pikacordPatched = true
                paintDot(R.color.status_ok)
                tvStateTitle.text = getString(R.string.state_installed_title)
                tvStatus.text = getString(R.string.status_installed)
                primaryAction = { openPikacord() }
                btnInstall.text = getString(R.string.action_open)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.VISIBLE
                pbProgress.visibility = View.GONE
            }
            is PipelineState.Failed -> {
                paintDot(R.color.status_err)
                tvStateTitle.text = getString(R.string.state_failed_title)
                tvStatus.text = state.message
                primaryAction = { startFlow() }
                btnInstall.text = getString(R.string.action_try_again)
                btnInstall.isEnabled = true
                btnReinstall.visibility = View.GONE
                pbProgress.visibility = View.GONE
            }
        }
        renderIconNote()
    }

    private fun paintDot(@ColorRes colorRes: Int) {
        ViewCompat.setBackgroundTintList(dotStatus, ColorStateList.valueOf(ContextCompat.getColor(this, colorRes)))
    }

    companion object {
        private const val INSTALLED_PACKAGE = "com.discord"
    }
}
