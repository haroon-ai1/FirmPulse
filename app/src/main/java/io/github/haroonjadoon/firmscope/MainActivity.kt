package io.github.haroonjadoon.firmscope

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.*
import android.net.Uri
import android.os.*
import android.text.TextUtils
import android.view.*
import android.widget.*
import io.github.haroonjadoon.firmscope.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private lateinit var store: FirmwareStore
    private lateinit var ui: PulseUi
    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var scrolling: ScrollView
    private var renderedTab = -1
    private lateinit var navigation: LinearLayout
    private lateinit var dock: PulseGlassDock
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private val worker = Executors.newSingleThreadExecutor()
    private var job: Future<*>? = null
    private var busy = false
    private var resumed = false
    private var visibleDialog: AlertDialog? = null
    private val starHandler = Handler(Looper.getMainLooper())
    private val starPrompt = Runnable { showStarPromptIfReady() }
    private var systemLanguage = PulseLocale.LANG_EN
    private var tab = 0
    private var activityMode = 0
    private var toolsFilter = 0
    private var toolsLimit = 30
    private var hiddenExpanded = false
    private var query = ""
    private var selected: JSONObject? = null
    private var modelCode = ""
    private var regionCode = ""
    private val tabIconKeys = listOf("home", "devices", "activity", "tools", "settings")
    private val modelSuggestions = listOf("SM-S926B","SM-S926U","SM-S926U1","SM-S926N","SM-S928B","SM-S928U","SM-S928U1","SM-S928N","SM-S921B","SM-S921U","SM-S921U1","SM-S938B","SM-S938U","SM-S938U1","SM-S938N","SM-S936B","SM-S931B","SM-S918B","SM-S918U","SM-S918U1","SM-S916B","SM-S911B","SM-A556B","SM-A546B","SM-A356B")

    override fun attachBaseContext(newBase: Context) {
        systemLanguage = PulseLocale.detectSystemLanguage(newBase)
        super.attachBaseContext(PulseLocale.wrap(newBase))
    }

    private fun tabLabels() = listOf(
        getString(R.string.tab_home),
        getString(R.string.tab_devices),
        getString(R.string.tab_activity),
        getString(R.string.tab_tools),
        getString(R.string.tab_settings)
    )

    private fun cscSuggestions() = resources.getStringArray(R.array.csc_suggestions).toList()

    private fun activeLocale() = PulseLocale.activeLocale(this)

    private fun formatCodeMonth(build: String): String {
        val ym = FirmwareCore.codeYearMonth(build) ?: return ""
        val months = resources.getStringArray(R.array.month_names)
        val monthName = months.getOrNull(ym[1] - 1) ?: return ""
        return getString(R.string.month_year_format, monthName, ym[0])
    }

    private fun choiceLabel(choice: FirmwareCore.TestChoice): String = when (choice.kind) {
        FirmwareCore.ChoiceKind.BETA_STYLE -> getString(R.string.choice_beta_style)
        FirmwareCore.ChoiceKind.IN_TESTING -> getString(R.string.choice_in_testing)
        FirmwareCore.ChoiceKind.TEST_CANDIDATE -> getString(R.string.choice_test_candidate)
        FirmwareCore.ChoiceKind.NOT_IDENTIFIED -> getString(R.string.choice_not_identified)
        FirmwareCore.ChoiceKind.NO_TEST_DATA -> getString(R.string.choice_no_test_data)
    }

    private fun choiceExplanation(choice: FirmwareCore.TestChoice): String = when (choice.explanationKind) {
        FirmwareCore.ExplanationKind.MATCHES_LATEST_HASH -> getString(R.string.explanation_matches_latest_hash)
        FirmwareCore.ExplanationKind.LISTED_LATEST -> getString(R.string.explanation_listed_latest)
        FirmwareCore.ExplanationKind.FOUND_CANDIDATE -> getString(R.string.explanation_found_candidate)
        FirmwareCore.ExplanationKind.FOUND_BETA -> getString(R.string.explanation_found_beta)
        FirmwareCore.ExplanationKind.OVERLAP_RELEASED -> getString(R.string.explanation_overlap_released)
        FirmwareCore.ExplanationKind.LIST_UNIDENTIFIED -> getString(R.string.explanation_list_unidentified)
        FirmwareCore.ExplanationKind.NO_IDENTIFIERS -> getString(R.string.explanation_no_identifiers)
    }

    private fun olderReason(snapshot: JSONObject, build: String): String =
        store.olderTestLocalizedReason(this, snapshot, build, ::formatCodeMonth)

    private fun cadenceLabel(code: String): String = when (code) {
        "Monthly" -> getString(R.string.cadence_monthly)
        "Quarterly" -> getString(R.string.cadence_quarterly)
        "Twice a year" -> getString(R.string.cadence_biannual)
        else -> code
    }

    private fun formatSavedCadence(model: String): String {
        val time = store.prefs.getLong("cadenceTime:$model", 0L)
        if (time > 0L) {
            val code = store.prefs.getString("cadenceCode:$model", "").orEmpty()
            val name = store.prefs.getString("cadenceName:$model", "").orEmpty()
            return if (code.isEmpty()) getString(R.string.cadence_unconfirmed)
            else getString(R.string.cadence_result, name, cadenceLabel(code), date(time))
        }
        return store.prefs.getString("cadence:$model", "").orEmpty()
    }

    private fun languageLabel(): String = when (PulseLocale.savedMode(this)) {
        PulseLocale.LANG_EN -> PulseLocale.nativeLabel(PulseLocale.LANG_EN)
        PulseLocale.LANG_ZH -> PulseLocale.nativeLabel(PulseLocale.LANG_ZH)
        PulseLocale.LANG_KO -> PulseLocale.nativeLabel(PulseLocale.LANG_KO)
        else -> getString(R.string.language_system)
    }

    private fun entriesText(count: Int) = resources.getQuantityString(R.plurals.entries_count, count, count)
    private fun hoursText(hours: Int) = resources.getQuantityString(R.plurals.hours_count, hours, hours)

    private fun deviceError(error: IllegalArgumentException): Pair<Boolean, String> =
        if (error.message.orEmpty().startsWith("CSC")) true to getString(R.string.error_csc_invalid)
        else false to getString(R.string.error_model_invalid)

    private fun variantError(error: IllegalArgumentException): String =
        if (error.message.orEmpty().contains("ending", true)) getString(R.string.error_model_ending)
        else getString(R.string.error_model_variant_base)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if(Build.VERSION.SDK_INT>=30)window.setDecorFitsSystemWindows(false)
        store=FirmwareStore(this)
        modelCode=state?.getString("model") ?: store.prefs.getString("lastModel",if(Build.MANUFACTURER.equals("samsung",true)) FirmwareCore.normalizeModel(Build.MODEL).takeIf { it.matches(Regex("[A-Z]{2,3}-[A-Z0-9]{3,12}")) }.orEmpty() else "").orEmpty()
        regionCode=state?.getString("csc") ?: store.prefs.getString("lastCsc","").orEmpty()
        tab=state?.getInt("tab") ?: 0
        activityMode=state?.getInt("activityMode") ?: 0
        toolsFilter=state?.getInt("toolsFilter") ?: 0
        query=state?.getString("query").orEmpty()
        selected=state?.getString("selected")?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: store.result("$modelCode:$regionCode") ?: store.last()?.takeIf { it.optString("model")==modelCode && it.optString("csc")==regionCode }
        intent.getStringExtra("device")?.let { selectKey(it) }
        buildShell()
        WatchJob.schedule(this)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);intent.getStringExtra("device")?.let { selectKey(it);tab=0;render() } }
    private fun selectKey(key: String) { runCatching { store.device(key) }.getOrNull()?.let { modelCode=it.model;regionCode=it.csc;selected=store.result(key);saveSelection() } }
    private fun saveSelection() { store.prefs.edit().putString("lastModel",modelCode).putString("lastCsc",regionCode).apply() }
    private fun buildShell() {
        val theme=store.prefs.getString("theme","system")
        val dark=theme=="dark" || (theme=="system" && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES)
        ui=PulseUi(this,dark)
        if(Build.VERSION.SDK_INT<30) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility=if(dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        @Suppress("DEPRECATION")
        window.statusBarColor=ui.background
        @Suppress("DEPRECATION")
        window.navigationBarColor=ui.background
        root=FrameLayout(this).apply { background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(ui.background,Color.parseColor(if(dark) "#101C2D" else "#E7EDF7"))) }
        val shell=ui.col();root.addView(shell,FrameLayout.LayoutParams(-1,-1))
        val header=ui.row().apply { setPadding(ui.dp(20),ui.dp(12),ui.dp(20),ui.dp(8)) }
        header.addView(PulseIcon(this,"pulse",ui.blue),LinearLayout.LayoutParams(ui.dp(28),ui.dp(28)).apply { rightMargin=ui.dp(10) })
        header.addView(ui.label(getString(R.string.app_name),22,ui.ink,true),ui.weight())
        header.addView(ui.icon("bell",getString(R.string.cd_notification_settings)) { tab=4;render() },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)))
        shell.addView(header)
        val message=ui.row().apply { setPadding(ui.dp(20),0,ui.dp(20),ui.dp(5)) }
        progress=ProgressBar(this).apply { visibility=View.GONE }
        message.addView(progress,LinearLayout.LayoutParams(ui.dp(18),ui.dp(18)).apply { rightMargin=ui.dp(8) })
        status=ui.label(getString(R.string.status_idle),11,ui.muted);message.addView(status,ui.weight());shell.addView(message)
        val scroll=ScrollView(this).apply { isFillViewport=true;isVerticalScrollBarEnabled=false }
        scrolling=scroll;renderedTab=-1
        content=ui.col().apply { setPadding(ui.dp(18),ui.dp(10),ui.dp(18),ui.dp(112)) }
        scroll.addView(content);shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        dock=PulseGlassDock(this,ui).apply { glass=store.prefs.getBoolean("glass",true) }
        navigation=ui.row().apply { setPadding(ui.dp(5),ui.dp(5),ui.dp(5),ui.dp(5)) }
        dock.addView(navigation,FrameLayout.LayoutParams(-1,-2))
        root.addView(dock,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply { leftMargin=ui.dp(14);rightMargin=ui.dp(14);bottomMargin=ui.dp(12) })
        val labels=tabLabels()
        labels.forEachIndexed { index,name ->
            val item=ui.col().apply {
                gravity=Gravity.CENTER;minimumHeight=ui.dp(58);setPadding(ui.dp(2),ui.dp(7),ui.dp(2),ui.dp(7))
                contentDescription=name;isClickable=true;isFocusable=true
                background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(30,160,195,255)),null,ui.shape(radius=25))
                setOnClickListener { if(tab!=index) { tab=index;query="";toolsLimit=30;hiddenExpanded=false;render() } }
                PulseMotion.press(this)
            }
            item.addView(PulseIcon(this,tabIconKeys[index],ui.muted),LinearLayout.LayoutParams(ui.dp(21),ui.dp(21)))
            item.addView(ui.label(name,10,ui.muted).apply { maxLines=1;ellipsize=TextUtils.TruncateAt.END;gravity=Gravity.CENTER },LinearLayout.LayoutParams(-2,-2).apply { topMargin=ui.dp(4) })
            navigation.addView(item,ui.weight())
        }
        scroll.setOnScrollChangeListener { _,_,_,_,_->dock.refreshBackdrop(scrolling) }
        root.setOnApplyWindowInsetsListener { _,insets ->
            if(Build.VERSION.SDK_INT>=30) {
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime() or WindowInsets.Type.mandatorySystemGestures())
                root.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                root.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            }
            if(Build.VERSION.SDK_INT>=30)WindowInsets.CONSUMED else insets
        }
        setContentView(root)
        if(Build.VERSION.SDK_INT>=30)window.decorView.post {
            val appearance=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if(dark)0 else appearance,appearance)
        }
        root.requestApplyInsets();render()
    }
    private fun render() {
        val savedScroll=scrolling.scrollY
        val previousTab=renderedTab;val changedTab=previousTab!=tab;renderedTab=tab
        content.animate().cancel();content.alpha=1f;content.translationX=0f
        content.removeAllViews()
        tabIconKeys.indices.forEach { index ->
            val item=navigation.getChildAt(index) as LinearLayout
            item.isSelected=index==tab
            if(Build.VERSION.SDK_INT>=30)item.stateDescription=if(index==tab) getString(R.string.state_selected) else null
            val tint=if(index==tab) ui.blueInk else ui.muted
            (item.getChildAt(0) as PulseIcon).setTint(tint)
            (item.getChildAt(1) as TextView).setTextColor(tint)
        }
        dock.select(tab,changedTab&&previousTab>=0)
        when(tab) { 0->home();1->devices();2->activity();3->tools();else->settings() }
        progress.visibility=if(busy) View.VISIBLE else View.GONE
        if(!busy)updateStatus()
        if(changedTab) {
            scrolling.scrollTo(0,0)
            if(previousTab>=0)PulseMotion.enter(content,if(tab>previousTab)1 else -1)
        }
        scrolling.post { scrolling.scrollTo(0,if(changedTab)0 else savedScroll) }
        dock.refreshBackdrop(scrolling)
    }
    private fun updateStatus() {
        val snapshot=selected
        status.text=if(snapshot==null) getString(R.string.status_idle) else {
            val ok=listOf("test","official").count { snapshot.optJSONObject(it)?.optString("status")=="OK" }
            getString(R.string.status_updated,shortTime(snapshot.optLong("time")),ok)
        }
    }
    private fun selector(parent: LinearLayout=content) {
        val card=ui.card(parent)
        val row=ui.row()
        val texts=ui.col()
        val name=selected?.optJSONObject("notes")?.optString("name").orEmpty()
        texts.addView(ui.label(name.ifEmpty { modelCode.ifEmpty { getString(R.string.selector_choose_phone) } },16,ui.ink,true))
        texts.addView(ui.label(if(modelCode.isEmpty()||regionCode.isEmpty()) getString(R.string.selector_enter_codes) else "$modelCode · $regionCode",12,ui.muted),ui.margin(5))
        row.addView(texts,ui.weight());row.addView(ui.icon("edit",getString(R.string.cd_change_model_region)) { searchDialog() },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)))
        card.addView(row)
        if(modelCode.startsWith("SM-S")) {
            val notice=ui.card(parent,"notice")
            notice.addView(ui.label(getString(R.string.s_series_title),13,ui.warning,true))
            notice.addView(ui.label(getString(R.string.s_series_message),12,ui.muted),ui.margin(5))
        }
    }
    private fun home() {
        selector()
        val snapshot=selected
        if(snapshot==null) {
            val card=ui.card(content,"blue")
            card.addView(ui.pill(getString(R.string.pill_test_builds)));card.addView(ui.label(getString(R.string.home_empty_title),22,ui.ink,true),ui.margin(10,8))
            card.addView(ui.label(getString(R.string.home_empty_subtitle),13,ui.muted))
            card.addView(ui.action(getString(R.string.action_choose_phone),true) { searchDialog() },ui.margin(14))
        } else {
            testCard(snapshot)
            content.addView(ui.action(getString(R.string.action_check_again),true) { checkCurrent() },ui.margin(0,12))
            releasedCard(snapshot)
            installedCard(snapshot)
            val change=snapshot.optJSONArray("changes") ?: JSONArray()
            if(change.length()>0) {
                val card=ui.card(content);card.addView(ui.label(getString(R.string.home_recent_changes),14,ui.ink,true))
                card.addView(ui.label(eventTitle(change.getJSONObject(0)),13,ui.muted),ui.margin(7))
                ui.setting(card,getString(R.string.home_view_activity)) { tab=2;activityMode=0;render() }
            }
        }
        if(snapshot!=null) {
            val r=ui.row();r.addView(ui.action(getString(R.string.action_change_phone)) { searchDialog() },ui.weight());r.addView(ui.action(getString(R.string.action_save_device)) { saveCurrent() },ui.weight().apply { leftMargin=ui.dp(8) });content.addView(r)
        }
    }
    private fun testCard(snapshot: JSONObject) {
        val data=snapshot.getJSONObject("test")
        val card=ui.card(content,"blue")
        val heading=ui.row();heading.addView(ui.pill(getString(R.string.pill_test_builds)));heading.addView(Space(this),ui.weight())
        heading.addView(ui.icon("share",getString(R.string.cd_share_test_card)) { shareCard(store.choice(snapshot).build) },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)))
        heading.addView(ui.icon("info",getString(R.string.cd_about_result)) {
            val choice=store.choice(snapshot);val info=store.summary(snapshot)
            textDialog(getString(R.string.dialog_test_result_title),getString(R.string.dialog_test_result_body,choiceExplanation(choice),maxOf(0,info.hiddenCount-verifiedCount(snapshot)),info.releasedOverlapCount))
        },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)));card.addView(heading)
        if(data.optString("status")!="OK") {
            card.addView(ui.label(getString(R.string.test_check_failed),21,ui.ink,true),ui.margin(10,6));card.addView(ui.label(failure(data),13,ui.muted));return
        }
        val choice=store.choice(snapshot);val info=store.summary(snapshot)
        card.addView(ui.label(if(choice.build.isEmpty()) choiceLabel(choice) else FirmwareCore.shortBuild(choice.build).ifEmpty { FirmwareCore.ap(choice.build) },22,ui.ink,true),ui.margin(4,6))
        if(choice.build.isNotEmpty())card.addView(ui.label(choiceLabel(choice),13,ui.blueInk,true),ui.margin(0,6))
        olderBuildNotice(card,snapshot,choice.build)
        card.addView(ui.label(if(choice.build.isEmpty()) getString(R.string.test_latest_unavailable) else if(choice.published) getString(R.string.test_listed_latest) else getString(R.string.test_status_unconfirmed),12,ui.muted))
        val android=data.optString("android")
        if(android.isNotEmpty())card.addView(ui.label(getString(R.string.test_android_listed,android),13,ui.muted),ui.margin(7))
        val count=(store.feed(data).previous+store.feed(data).latest).filter { it.isNotEmpty() }.distinct().size
        val matched=verifiedCount(snapshot)
        val named=(store.feed(data).previous+store.feed(data).latest).filter { it.isNotEmpty() }.distinct().count { !FirmwareCore.isHash(it) }+matched
        card.addView(ui.label(getString(R.string.test_counts_summary,entriesText(count),info.releasedOverlapCount,maxOf(0,named-info.releasedOverlapCount)),11,ui.muted),ui.margin(8,2))
        ui.setting(card,if(choice.build.isEmpty()) getString(R.string.action_explore_test_entries) else getString(R.string.action_view_build_details)) {
            if(choice.build.isEmpty()) { tab=3;render() } else buildDetails(choice.build,snapshot,true)
        }
        if(info.betaClue.isNotEmpty() && info.betaClue!=choice.build) {
            val beta=ui.card(content,"blue")
            val betaHeading=ui.row();betaHeading.addView(ui.pill(getString(R.string.pill_beta_style_build)));betaHeading.addView(Space(this),ui.weight())
            betaHeading.addView(ui.icon("share",getString(R.string.cd_share_beta_card)) { shareCard(info.betaClue) },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)));beta.addView(betaHeading)
            beta.addView(ui.label(FirmwareCore.shortBuild(info.betaClue),20,ui.ink,true),ui.margin(8,4))
            olderBuildNotice(beta,snapshot,info.betaClue)
            beta.addView(ui.label(getString(R.string.beta_availability_unconfirmed),12,ui.muted));ui.setting(beta,getString(R.string.action_view_beta_build)) { buildDetails(info.betaClue,snapshot,true) }
        }
    }
    private fun olderBuildNotice(parent: LinearLayout,snapshot: JSONObject,build: String) {
        val reason=olderReason(snapshot,build)
        if(reason.isEmpty())return
        parent.addView(ui.label(getString(R.string.older_build_title),13,ui.warning,true),ui.margin(9,4))
        parent.addView(ui.label(getString(R.string.older_build_subtitle),12,ui.muted))
        ui.setting(parent,getString(R.string.older_build_why)) { textDialog(getString(R.string.dialog_older_build_title),getString(R.string.dialog_older_build_body,reason)) }
    }
    private fun releasedCard(snapshot: JSONObject) {
        val data=snapshot.getJSONObject("official");val value=data.optString("latest")
        val card=ui.card(content,"mint")
        val heading=ui.row();heading.addView(ui.pill(getString(R.string.pill_latest_available),true));heading.addView(Space(this),ui.weight())
        heading.addView(ui.icon("share",getString(R.string.cd_share_released_card)) { shareCard() },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)));card.addView(heading)
        if(data.optString("status")!="OK") { card.addView(ui.label(getString(R.string.released_check_failed),17,ui.ink,true),ui.margin(8,4));card.addView(ui.label(failure(data),12,ui.muted));return }
        val row=ui.row();row.addView(ui.label(if(value.isEmpty()) getString(R.string.released_no_latest) else if(FirmwareCore.isHash(value)) getString(R.string.released_name_hidden) else FirmwareCore.shortBuild(value).ifEmpty { FirmwareCore.ap(value) },21,ui.ink,true),ui.weight())
        if(data.optString("android").isNotEmpty())row.addView(ui.label(getString(R.string.android_version_value,data.optString("android")),13,ui.muted),LinearLayout.LayoutParams(-2,-2).apply { leftMargin=ui.dp(8) })
        card.addView(row,ui.margin(8,4))
        bestNote(snapshot)?.let { note ->
            val fields=listOfNotNull(note.optString("date").takeIf { it.isNotEmpty() }?.let { getString(R.string.published_date_line,it) },note.optString("patch").takeIf { it.isNotEmpty() }?.let { getString(R.string.security_patch_line,it) })
            if(fields.isNotEmpty())card.addView(ui.label(fields.joinToString("\n"),12,ui.muted),ui.margin(6))
        }
        ui.setting(card,getString(R.string.action_release_notes_full_build)) { buildDetails(value,snapshot,false) }
    }
    private fun installedCard(snapshot: JSONObject) {
        if(!Build.MANUFACTURER.equals("samsung",true) || FirmwareCore.normalizeModel(Build.MODEL)!=snapshot.getString("model")) return
        val card=ui.card(content)
        card.addView(ui.label(getString(R.string.installed_card_title),13,ui.ink,true));val released=snapshot.getJSONObject("official").optString("latest")
        val installed=Build.DISPLAY
        card.addView(ui.label(installed,12,ui.muted).apply { setTextIsSelectable(true) },ui.margin(6))
        ui.line(card,getString(R.string.label_android),Build.VERSION.RELEASE)
        ui.line(card,getString(R.string.label_security_patch),Build.VERSION.SECURITY_PATCH.ifEmpty { getString(R.string.value_not_reported) })
        if(released.isNotEmpty() && !FirmwareCore.isHash(released)) card.addView(ui.label(if(installed.contains(FirmwareCore.ap(released))) getString(R.string.installed_matches_released) else getString(R.string.installed_differs_released),12,ui.blueInk),ui.margin(6))
        ui.setting(card,getString(R.string.action_more_phone_info)) {
            textDialog(getString(R.string.dialog_this_phone_title),getString(R.string.dialog_this_phone_body,Build.MODEL,Build.VERSION.RELEASE,Build.DISPLAY,Build.VERSION.SECURITY_PATCH,runCatching { Build.getRadioVersion() }.getOrNull().orEmpty().ifEmpty { getString(R.string.value_not_reported) }))
        }
    }
    private fun bestNote(snapshot: JSONObject): JSONObject? {
        val build=FirmwareCore.ap(snapshot.getJSONObject("official").optString("latest"))
        val notes=snapshot.optJSONObject("notes")?.optJSONArray("releases") ?: return null
        for(i in 0 until notes.length()) { val note=notes.getJSONObject(i);if(note.optString("build")==build)return note }
        return null
    }
    private fun failure(data: JSONObject)=when(data.optString("status")) {
        "NOT_FOUND"->getString(R.string.failure_not_found)
        "HTTP_ERROR"->getString(R.string.failure_http_error,data.optInt("httpCode"))
        "PARSE_ERROR"->getString(R.string.failure_parse_error)
        else->getString(R.string.failure_network)
    }
    private fun devices() {
        ui.section(content,getString(R.string.section_your_devices))
        content.addView(ui.action(getString(R.string.action_add_device),true) { searchDialog(true) },ui.margin(0,12))
        val saved=store.devices()
        if(saved.isEmpty()) content.addView(ui.label(getString(R.string.devices_empty),14,ui.muted))
        saved.forEach { key ->
            val d=store.device(key);val result=store.result(key);val card=ui.card(content)
            val row=ui.row();val title=ui.col();title.addView(ui.label(result?.optJSONObject("notes")?.optString("name").orEmpty().ifEmpty { d.model },16,ui.ink,true));title.addView(ui.label("${d.model} · ${d.csc}",12,ui.muted),ui.margin(4));row.addView(title,ui.weight())
            val watch=Switch(this).apply { contentDescription=getString(R.string.cd_watch_device,d.model,d.csc);text=getString(R.string.action_watch);textSize=11f;setTextColor(ui.muted);isChecked=store.watched().contains(key);ui.tintSwitch(this);setOnCheckedChangeListener { _,checked -> store.saveDevice(d,checked);WatchJob.schedule(this@MainActivity) } };row.addView(watch);card.addView(row)
            if(result!=null) {
                val badges=ui.row();val released=result.getJSONObject("official").optString("latest")
                if(released.isNotEmpty()&&!FirmwareCore.isHash(released))badges.addView(ui.pill(FirmwareCore.shortBuild(released).ifEmpty { getString(R.string.pill_released_short) },true))
                val test=if(result.getJSONObject("test").optString("status")=="OK") store.choice(result).build else ""
                badges.addView(ui.pill(if(test.isEmpty()) getString(R.string.pill_test_unknown) else getString(R.string.pill_test_build,FirmwareCore.shortBuild(test))),LinearLayout.LayoutParams(-2,-2).apply { if(badges.childCount>0)leftMargin=ui.dp(7) })
                card.addView(badges,ui.margin(10,6));card.addView(ui.label(getString(R.string.checked_time,date(result.optLong("time"))),11,ui.muted))
            }
            val actions=ui.row();actions.addView(ui.action(getString(R.string.action_open)) { selectKey(key);tab=0;render() },ui.weight());actions.addView(ui.action(getString(R.string.action_check)) { checkDevice(d) },ui.weight().apply { leftMargin=ui.dp(6) });card.addView(actions,ui.margin(9))
            ui.destructive(card,getString(R.string.action_remove_device)) { confirm(getString(R.string.confirm_remove_device_title,d.model,d.csc),getString(R.string.confirm_remove_device_message)) { store.removeDevice(key);WatchJob.schedule(this);render() } }
        }
        content.addView(ui.action(getString(R.string.action_check_all_saved),true) { batch(saved) },ui.margin(2,9))
        content.addView(ui.action(getString(R.string.action_compare_regions)) { compareDialog() },ui.margin(0,9))
        ui.setting(content,getString(R.string.action_watchlist_help)) { textDialog(getString(R.string.dialog_watchlist_title),getString(R.string.dialog_watchlist_body)) }
    }
    private fun activity() {
        ui.section(content,getString(R.string.section_activity))
        val segments=ui.row()
        listOf(getString(R.string.segment_changes),getString(R.string.segment_releases)).forEachIndexed { i,name->segments.addView(ui.action(name,activityMode==i) { activityMode=i;render() },ui.weight().apply { if(i>0)leftMargin=ui.dp(7) }) };content.addView(segments,ui.margin(0,12))
        if(activityMode==1) { releaseHistory();return }
        val events=store.array("events")
        if(events.length()==0)content.addView(ui.label(getString(R.string.activity_empty),14,ui.muted))
        for(i in 0 until minOf(events.length(),50)) {
            val event=events.getJSONObject(i);val card=ui.card(content,if(event.optString("kind").contains("official")) "mint" else "blue")
            card.addView(ui.label(eventTitle(event),15,ui.ink,true));card.addView(ui.label("${event.optString("model")} · ${event.optString("csc")}\n${date(event.optLong("time"))}",12,ui.muted),ui.margin(6))
            val a=event.optJSONArray("added")?:JSONArray();val r=event.optJSONArray("removed")?:JSONArray()
            if(a.length()+r.length()>0)card.addView(ui.label(getString(R.string.event_diff_summary,a.length(),r.length()),12,ui.muted),ui.margin(6))
            ui.setting(card,getString(R.string.action_view_change)) { textDialog(getString(R.string.dialog_firmware_change_title),eventText(event)) }
        }
        val history=store.array("history")
        content.addView(ui.action(getString(R.string.action_open_saved_checks,history.length())) {
            if(history.length()==0)toast(getString(R.string.toast_no_saved_checks)) else {
                val labels=(0 until history.length()).map { val h=history.getJSONObject(it);"${h.optString("model")} / ${h.optString("csc")}\n${date(h.optLong("time"))}" }
                choose(getString(R.string.dialog_saved_checks_title),labels) { i->selected=history.getJSONObject(i);modelCode=selected!!.getString("model");regionCode=selected!!.getString("csc");tab=0;render();status.text=getString(R.string.status_viewing_saved) }
            }
        },ui.margin(3))
    }
    private fun eventTitle(event: JSONObject): String {
        val kind=event.optString("kind")
        if(kind.startsWith("first:"))return if(kind.endsWith("test")) getString(R.string.event_first_test_saved) else getString(R.string.event_first_released_saved)
        return if(kind=="test") getString(R.string.event_test_changed) else getString(R.string.event_released_changed)
    }
    private fun eventText(event: JSONObject)=buildString {
        append("${event.optString("model")} / ${event.optString("csc")}\n${getString(R.string.event_observed,date(event.optLong("time")))}\n\n${eventTitle(event)}\n")
        for(kind in listOf("added","removed")) {
            val values=event.optJSONArray(kind)?:JSONArray()
            val heading=if(kind=="added") getString(R.string.event_added_heading,values.length()) else getString(R.string.event_removed_heading,values.length())
            append("\n$heading\n")
            for(i in 0 until values.length())append("${values.getString(i)}\n")
        }
        append("\n${getString(R.string.event_test_disclaimer)}")
    }
    private fun releaseHistory() {
        selector()
        val snapshot=selected ?: return
        val metadata=snapshot.optJSONObject("notes")?:JSONObject();val notes=metadata.optJSONArray("releases")?:JSONArray()
        if(notes.length()==0) {
            content.addView(ui.label(getString(R.string.release_notes_unavailable),12,ui.muted),ui.margin(0,10))
            val feed=store.feed(snapshot.getJSONObject("official"))
            (listOf(feed.latest)+feed.previous).filter { it.isNotEmpty()&&!FirmwareCore.isHash(it) }.distinct().take(30).forEach { build->
                val card=ui.card(content,"mint");card.addView(ui.pill(getString(R.string.pill_released),true))
                card.addView(ui.label(FirmwareCore.shortBuild(build).ifEmpty { FirmwareCore.ap(build) },20,ui.ink,true),ui.margin(8,4))
                ui.setting(card,getString(R.string.action_view_build)) { buildDetails(build,snapshot,false) }
            }
        }
        for(i in 0 until notes.length()) {
            val note=notes.getJSONObject(i);val card=ui.card(content,"mint")
            card.addView(ui.pill(getString(R.string.pill_released),true));card.addView(ui.label(FirmwareCore.shortBuild(note.optString("build")).ifEmpty { note.optString("build") },20,ui.ink,true),ui.margin(9,4))
            val notListed=getString(R.string.value_not_listed)
            ui.line(card,getString(R.string.label_published),note.optString("date").ifEmpty { notListed });ui.line(card,getString(R.string.label_android),note.optString("android").ifEmpty { notListed });ui.line(card,getString(R.string.label_security_patch),note.optString("patch").ifEmpty { notListed })
            ui.setting(card,getString(R.string.action_whats_changed)) { textDialog(getString(R.string.dialog_release_notes_title),noteText(note)) }
        }
        content.addView(ui.action(getString(R.string.action_open_release_notes)) { open(metadata.optString("source")) },ui.margin(2,9))
        content.addView(ui.action(getString(R.string.action_check_security_schedule)) { support() },ui.margin(0,8))
        val support=formatSavedCadence(modelCode)
        if(support.isNotEmpty())content.addView(ui.label(support,13,ui.muted))
    }
    private fun noteText(note: JSONObject): String {
        val notListed=getString(R.string.value_not_listed)
        return getString(
            R.string.release_note_body,
            note.optString("build"),
            note.optString("android").ifEmpty { notListed },
            note.optString("date").ifEmpty { notListed },
            note.optString("patch").ifEmpty { notListed },
            note.optString("notes").ifEmpty { getString(R.string.value_no_description) }
        )
    }
    private fun support() {
        val name=selected?.optJSONObject("notes")?.optString("name").orEmpty()
        val model=modelCode
        if(name.isEmpty()) { toast(getString(R.string.toast_check_release_notes_first));return }
        runWork(getString(R.string.status_checking_support),{
            val (cadence,time)=store.support(name)
            store.prefs.edit().putString("cadenceCode:$model",cadence).putString("cadenceName:$model",name).putLong("cadenceTime:$model",time).remove("cadence:$model").apply()
            if(cadence.isEmpty()) getString(R.string.cadence_unconfirmed)
            else getString(R.string.cadence_result,name,cadenceLabel(cadence),date(time))
        }) { textDialog(getString(R.string.dialog_security_schedule_title),it as String);render() }
    }
    private fun tools() {
        ui.section(content,getString(R.string.section_build_explorer))
        selector()
        val snapshot=selected
        if(snapshot==null) { content.addView(ui.action(getString(R.string.action_check_phone_first),true) { searchDialog() });return }
        val data=snapshot.getJSONObject("test")
        if(data.optString("status")!="OK") { content.addView(ui.label(failure(data),14,ui.muted));return }
        val search=entryField(getString(R.string.hint_search_build),query)
        content.addView(search,ui.margin(0,6))
        content.addView(ui.action(getString(R.string.action_filter_results)) { query=search.text.toString().trim();toolsLimit=30;render() },ui.margin(0,10))
        val filters=ui.row();listOf(getString(R.string.filter_all),getString(R.string.filter_hidden),getString(R.string.filter_matched)).forEachIndexed { i,name->filters.addView(ui.action(name,toolsFilter==i) { query=search.text.toString().trim();toolsFilter=i;toolsLimit=30;render() },ui.weight().apply { if(i>0)leftMargin=ui.dp(5) }) };content.addView(filters,ui.margin(0,12))
        val values=(store.feed(data).latest.let { if(it.isEmpty()) emptyList() else listOf(it) }+store.feed(data).previous).distinct()
        val matches=store.matches(snapshot)
        val filtered=values.filter { value->val match=matches[value.lowercase()].orEmpty(); val verified=FirmwareCore.matchesCandidate(value,match);(query.isEmpty() || value.contains(query,true) || match.contains(query,true)) && (toolsFilter==0 || toolsFilter==1&&FirmwareCore.isHash(value)&&!verified || toolsFilter==2&&verified) }
        content.addView(ui.label(getString(R.string.tools_filtered_summary,entriesText(filtered.size),verifiedCount(snapshot)),12,ui.muted),ui.margin(0,10))
        content.addView(ui.action(getString(R.string.action_find_names_locally),true) { findNames() },ui.margin(0,8))
        content.addView(ui.action(getString(R.string.action_check_known_name)) { verifyDialog() },ui.margin(0,12))
        val named=filtered.filter { value->!FirmwareCore.isHash(value)||FirmwareCore.matchesCandidate(value,matches[value.lowercase()].orEmpty()) }
        val hidden=filtered-named.toSet()
        fun entry(value: String) {
            val mapped=matches[value.lowercase()].orEmpty();val matched=FirmwareCore.matchesCandidate(value,mapped);val build=if(matched)mapped else if(!FirmwareCore.isHash(value))value else ""
            val released=build.isNotEmpty()&&FirmwareCore.isReleasedBuild(build,store.official(snapshot))
            val card=ui.card(content,if(released) "mint" else "normal")
            card.addView(ui.pill(when { released->getString(R.string.pill_already_released);matched->getString(R.string.pill_name_matched);build.isEmpty()->getString(R.string.pill_name_hidden);FirmwareCore.isBetaStyle(build)->getString(R.string.pill_beta_style);else->getString(R.string.pill_visible_build) },released))
            card.addView(ui.label(if(build.isEmpty()) value.take(8)+"…"+value.takeLast(6) else FirmwareCore.shortBuild(build).ifEmpty { FirmwareCore.ap(build) },19,ui.ink,true),ui.margin(8,4))
            val first=snapshot.optJSONObject("firstSeen")?.optLong(value,0) ?: 0
            if(first>0)card.addView(ui.label(getString(R.string.first_observed_here,date(first)),11,ui.muted),ui.margin(7))
            ui.setting(card,getString(R.string.action_full_entry_details)) { if(build.isEmpty())textDialog(getString(R.string.dialog_test_identifier_title),getString(R.string.dialog_test_identifier_body,value)) else buildDetails(build,snapshot,true,value) }
        }
        if(named.isNotEmpty()) {
            content.addView(ui.label(getString(R.string.tools_identified_heading,named.size),13,ui.ink,true),ui.margin(4,10))
            named.take(toolsLimit).forEach { entry(it) }
            if(named.size>toolsLimit)content.addView(ui.action(getString(R.string.action_show_more_identified)) { toolsLimit+=30;render() },ui.margin(0,10))
        }
        if(hidden.isNotEmpty()) {
            val expanded=hiddenExpanded||toolsFilter==1||query.isNotEmpty()
            val summary=ui.card(content);summary.addView(ui.pill(getString(R.string.pill_name_hidden)))
            ui.setting(summary,getString(R.string.tools_hidden_entries_count,hidden.size),if(expanded) getString(R.string.action_hide) else getString(R.string.action_show)) {
                if(toolsFilter==1||query.isNotEmpty()) { toolsFilter=0;query="" }
                hiddenExpanded=!expanded;toolsLimit=30;render()
            }
            if(expanded) {
                content.addView(ui.label(getString(R.string.tools_showing_count,minOf(toolsLimit,hidden.size),hidden.size),12,ui.muted),ui.margin(0,10))
                hidden.take(toolsLimit).forEach { entry(it) }
                if(hidden.size>toolsLimit)content.addView(ui.action(getString(R.string.action_show_30_more)) { toolsLimit+=30;render() },ui.margin(0,10))
            }
        }
        if(filtered.isEmpty())content.addView(ui.label(getString(R.string.tools_no_matching),14,ui.muted),ui.margin(2,12))
        content.addView(ui.action(getString(R.string.action_export_json_csv)) { exportResults() },ui.margin(0,8))
        content.addView(ui.action(getString(R.string.action_share_result_card)) { shareCard() },ui.margin(0,8))
        content.addView(ui.action(getString(R.string.action_share_full_report)) { shareText(report(snapshot)) },ui.margin(0,8))
        content.addView(ui.action(getString(R.string.action_open_test_list)) { open(data.optString("source")) },ui.margin(0,8))
    }
    private fun verifiedCount(snapshot: JSONObject): Int {
        val test=store.feed(snapshot.getJSONObject("test"));val matches=store.matches(snapshot)
        return (test.previous+test.latest).distinct().count { FirmwareCore.matchesCandidate(it,matches[it.lowercase()].orEmpty()) }
    }
    private fun buildDetails(build: String,snapshot: JSONObject,test: Boolean,identifier: String="") {
        val suffix=FirmwareCore.buildSuffix(build)
        val parts=build.split("/")
        val details=buildString {
            append("${snapshot.getString("model")} / ${snapshot.getString("csc")}\n\n$build\n")
            if(test) {
                olderReason(snapshot,build).takeIf { it.isNotEmpty() }?.let { append("\n${getString(R.string.details_older_build,it)}\n") }
                if(snapshot.getString("model").startsWith("SM-S"))append("\n${getString(R.string.details_s_series)}\n")
            }
            if(test)append("\n${getString(R.string.details_test_disclaimer)}\n")
            if(FirmwareCore.isReleasedBuild(build,store.official(snapshot)))append("\n${getString(R.string.details_also_released)}\n")
            if(identifier.isNotEmpty())append("\n${getString(R.string.details_samsung_identifier,identifier)}\n")
            if(suffix.isNotEmpty()) {
                append("\n${getString(R.string.details_build_code_section,suffix[1].digitToInt(36),suffix[2].toString(),suffix[5].toString(),formatCodeMonth(build))}\n")
                val released=FirmwareCore.buildSuffix(snapshot.getJSONObject("official").optString("latest"))
                if(test&&released.isNotEmpty())append("\n${if(released[1]==suffix[1]) getString(R.string.details_same_bootloader) else getString(R.string.details_different_bootloader)}\n")
            }
            if(parts.size==3)append("\n${getString(R.string.details_components,parts[0],parts[1],parts[2].ifEmpty { getString(R.string.value_not_provided) })}\n")
            if(!test)bestNote(snapshot)?.let { append("\n${noteText(it)}\n") }
        }
        textDialog(if(test) getString(R.string.dialog_test_build_details) else getString(R.string.dialog_released_build_details),details)
    }
    private fun findNames() {
        val snapshot=selected?.let { JSONObject(it.toString()) } ?: return
        if(snapshot.getJSONObject("test").optString("status")!="OK" || snapshot.getJSONObject("official").optString("latest").isEmpty()) { toast(getString(R.string.toast_need_released_and_test));return }
        val key=snapshot.getString("model")+":"+snapshot.getString("csc")
        runWork(getString(R.string.status_looking_for_names),{
            store.enrich(snapshot,true) { tried,found->runOnUiThread { if(!isDestroyed)status.text=getString(R.string.status_search_progress,tried,found) } }
            if(!Thread.currentThread().isInterrupted)store.retainMatches(snapshot)
            snapshot
        }) { value->if("$modelCode:$regionCode"==key)selected=value as JSONObject;render();textDialog(getString(R.string.dialog_local_search_finished),getString(R.string.dialog_local_search_body,snapshot.optInt("searchAttempts"),verifiedCount(snapshot))) }
    }
    private fun verifyDialog() {
        val snapshot=selected ?: run { toast(getString(R.string.toast_check_phone_first));return }
        if(busy) { toast(getString(R.string.toast_wait_current_check));return }
        val form=ui.col().apply { setPadding(ui.dp(20),ui.dp(10),ui.dp(20),0) }
        form.addView(ui.label(getString(R.string.verify_dialog_hint_text),13,ui.muted))
        val field=entryField(getString(R.string.hint_full_build_string));form.addView(field,ui.margin(10))
        val dialog=dialogBuilder().setTitle(getString(R.string.action_check_known_name)).setView(form).setPositiveButton(getString(R.string.action_check),null).setNegativeButton(getString(R.string.action_cancel),null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val guess=field.text.toString().trim();if(guess.isEmpty()||guess.length>300) { field.error=getString(R.string.error_enter_complete_build);return@setOnClickListener }
            if(store.verify(snapshot,guess)) { selected=snapshot;dialog.dismiss();render();textDialog(getString(R.string.dialog_name_verified_title),getString(R.string.dialog_name_verified_body)) }
            else field.error=getString(R.string.error_no_matching_identifier)
        } };dialog.show()
    }
    private fun settings() {
        ui.section(content,getString(R.string.section_settings))
        val developer=ui.card(content)
        developer.gravity=Gravity.CENTER_HORIZONTAL
        developer.addView(ui.label("H",26,ui.ink,true).apply {
            gravity=Gravity.CENTER
            background=android.graphics.drawable.GradientDrawable().apply { shape=android.graphics.drawable.GradientDrawable.OVAL;setColor(if(ui.dark)Color.parseColor("#283F55") else Color.parseColor("#DCEAFF")) }
        },LinearLayout.LayoutParams(ui.dp(56),ui.dp(56)).apply { topMargin=ui.dp(4);bottomMargin=ui.dp(10) })
        developer.addView(ui.label("Haroon",20,ui.ink,true).apply { gravity=Gravity.CENTER })
        developer.addView(ui.label(getString(R.string.developer_role),11,ui.muted),LinearLayout.LayoutParams(-2,-2).apply { topMargin=ui.dp(4);bottomMargin=ui.dp(12) })
        val socials=ui.row()
        listOf(getString(R.string.social_github) to "https://github.com/haroon-ai1",getString(R.string.social_website) to "https://haroon-ai1.vercel.app/",getString(R.string.social_linkedin) to "https://pk.linkedin.com/in/haroon-ai").forEachIndexed { i,(label,url)->
            socials.addView(ui.action(label) { open(url) },ui.weight().apply { if(i>0)leftMargin=ui.dp(6) })
        }
        developer.addView(socials,ui.margin())
        val appearance=ui.card(content);appearance.addView(ui.label(getString(R.string.settings_group_appearance),11,ui.muted,true))
        switchRow(appearance,getString(R.string.setting_glass_effects),store.prefs.getBoolean("glass",true)) { enabled->store.prefs.edit().putBoolean("glass",enabled).apply();dock.glass=enabled;dock.refreshBackdrop(scrolling) }
        switchRow(appearance,getString(R.string.setting_reduce_motion),store.prefs.getBoolean("reduceMotion",false)) { enabled->store.prefs.edit().putBoolean("reduceMotion",enabled).apply();if(enabled) { content.animate().cancel();content.alpha=1f;content.translationX=0f;dock.select(tab,false) } }
        ui.setting(appearance,getString(R.string.setting_theme),when(store.prefs.getString("theme","system")) { "dark"->getString(R.string.theme_dark);"light"->getString(R.string.theme_light);else->getString(R.string.theme_system) }) {
            if(busy) { toast(getString(R.string.toast_wait_check_finish));return@setting }
            choose(getString(R.string.dialog_choose_theme),listOf(getString(R.string.theme_dark),getString(R.string.theme_light),getString(R.string.theme_system))) { i->store.prefs.edit().putString("theme",listOf("dark","light","system")[i]).apply();buildShell() }
        }
        ui.setting(appearance,getString(R.string.setting_language),languageLabel()) {
            if(busy) { toast(getString(R.string.toast_wait_check_finish));return@setting }
            val systemOption=getString(R.string.language_system_with_detected,PulseLocale.nativeLabel(systemLanguage))
            val labels=listOf(systemOption,PulseLocale.nativeLabel(PulseLocale.LANG_EN),PulseLocale.nativeLabel(PulseLocale.LANG_ZH),PulseLocale.nativeLabel(PulseLocale.LANG_KO))
            val values=listOf(PulseLocale.MODE_SYSTEM,PulseLocale.LANG_EN,PulseLocale.LANG_ZH,PulseLocale.LANG_KO)
            choose(getString(R.string.dialog_choose_language),labels) { i->
                val next=values[i]
                if(PulseLocale.savedMode(this)!=next) {
                    store.prefs.edit().putString(PulseLocale.PREF_KEY,next).apply()
                    recreate()
                }
            }
        }
        val alerts=ui.card(content);alerts.addView(ui.label(getString(R.string.settings_group_notifications),11,ui.muted,true))
        switchRow(alerts,getString(R.string.setting_watchlist_alerts),store.prefs.getBoolean("alerts",false)) { enabled->
            if(enabled&&Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),31)
            else { store.prefs.edit().putBoolean("alerts",enabled).apply();if(!WatchJob.schedule(this))toast(getString(R.string.toast_schedule_failed));render() }
        }
        ui.setting(alerts,getString(R.string.setting_check_interval),hoursText(store.prefs.getInt("interval",6))) { choose(getString(R.string.setting_check_interval),listOf(getString(R.string.interval_1h),getString(R.string.interval_3h),getString(R.string.interval_6h),getString(R.string.interval_12h),getString(R.string.interval_24h))) { i->store.prefs.edit().putInt("interval",listOf(1,3,6,12,24)[i]).apply();WatchJob.schedule(this);render() } }
        switchRow(alerts,getString(R.string.setting_wifi_only),store.prefs.getBoolean("wifiOnly",true)) { enabled->store.prefs.edit().putBoolean("wifiOnly",enabled).apply();WatchJob.schedule(this) }
        ui.setting(alerts,getString(R.string.setting_how_alerts_work)) { textDialog(getString(R.string.setting_watchlist_alerts),getString(R.string.dialog_alerts_help_body)) }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)alerts.addView(ui.label(getString(R.string.notification_permission_off),12,ui.muted),ui.margin(7))
        ui.setting(alerts,getString(R.string.setting_android_notifications)) { openNotificationSettings() }
        val data=ui.card(content);data.addView(ui.label(getString(R.string.settings_group_data),11,ui.muted,true))
        ui.setting(data,getString(R.string.setting_export_devices)) { exportBookmarks() }
        ui.setting(data,getString(R.string.setting_import_devices)) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="application/json";addCategory(Intent.CATEGORY_OPENABLE) },42) }
        ui.setting(data,getString(R.string.setting_clear_history)) { confirm(getString(R.string.confirm_clear_history_title),getString(R.string.confirm_clear_history_message)) { store.clearHistory();selected=null;render() } }
        ui.setting(data,getString(R.string.setting_clear_matches)) { confirm(getString(R.string.confirm_clear_matches_title),getString(R.string.confirm_clear_matches_message)) { store.clearMatches();selected?.remove("localMatches");render() } }
        val about=ui.card(content);about.addView(ui.label(getString(R.string.settings_group_about),11,ui.muted,true))
        ui.setting(about,getString(R.string.setting_about_firmpulse),FirmwareCore.CLIENT_VERSION) { textDialog(getString(R.string.app_name),getString(R.string.dialog_about_body,FirmwareCore.CLIENT_VERSION)) }
        ui.setting(about,getString(R.string.setting_privacy_sources)) { textDialog(getString(R.string.setting_privacy_sources),getString(R.string.dialog_privacy_body)) }
        about.addView(ui.label(getString(R.string.about_android_min),11,ui.muted),ui.margin(8))
        val repo=ui.card(content,"blue")
        repo.addView(ui.label(getString(R.string.settings_group_support),11,ui.blueInk,true))
        ui.setting(repo,getString(R.string.setting_star_github)) { open("https://github.com/haroon-ai1/FirmPulse") }
    }
    private fun switchRow(parent: LinearLayout,title: String,checked: Boolean,changed: (Boolean)->Unit) {
        val row=ui.row();row.addView(ui.label(title,14),ui.weight());row.addView(Switch(this).apply { contentDescription=title;isChecked=checked;ui.tintSwitch(this);setOnCheckedChangeListener { _,value->changed(value) } });parent.addView(row,ui.margin(4,2))
    }
    private fun entryField(hint: String,value: String="")=EditText(this).apply {
        this.hint=hint;setText(value);setTextColor(ui.ink);setHintTextColor(ui.muted);textSize=14f;minHeight=ui.dp(50);isSingleLine=true;setPadding(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));background=ui.shape(radius=11);inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    private fun dropdown(values: List<String>,hint: String,value: String="")=AutoCompleteTextView(this).apply {
        this.hint=hint;setTextColor(ui.ink);setHintTextColor(ui.muted);textSize=14f;minHeight=ui.dp(50);isSingleLine=true;threshold=1
        setPadding(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));background=ui.shape(radius=11);setDropDownBackgroundDrawable(android.graphics.drawable.ColorDrawable(ui.surface))
        val adapter=object : ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_dropdown_item_1line,values) {
            override fun getView(position: Int,convert: View?,parent: ViewGroup): View = (super.getView(position,convert,parent) as TextView).apply { setTextColor(ui.ink);setBackgroundColor(ui.surface);minHeight=ui.dp(48);textSize=14f }
        };setAdapter(adapter);setText(value,false)
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    private fun showChoices(field: AutoCompleteTextView) {
        (field.adapter as? ArrayAdapter<*>)?.filter?.filter(null) { if(field.isAttachedToWindow)field.showDropDown() }
    }
    private fun searchDialog(save: Boolean=false) {
        if(busy) { toast(getString(R.string.toast_wait_current_check_finish));return }
        val form=ui.col().apply { setPadding(ui.dp(18),ui.dp(10),ui.dp(18),ui.dp(14)) }
        form.addView(ui.label(getString(R.string.label_phone_model),12,ui.ink,true),ui.margin(12,6))
        val suggestions=(store.devices().map { store.device(it).model }+modelSuggestions).distinct()
        val model=dropdown(suggestions,getString(R.string.hint_model_example),modelCode)
        val modelRow=ui.row();modelRow.addView(model,ui.weight());modelRow.addView(ui.icon("dropdown",getString(R.string.cd_show_model_choices)) { showChoices(model) },LinearLayout.LayoutParams(ui.dp(48),ui.dp(50)).apply { leftMargin=ui.dp(5) });form.addView(modelRow)
        form.addView(ui.action(getString(R.string.action_choose_ending)) {
            val variants=listOf("B","U","U1","N","W","0","E","F","M","C","Q")
            choose(getString(R.string.dialog_choose_ending),variants) { i->try { model.setText(FirmwareCore.withVariant(model.text.toString(),variants[i]),false) } catch(e: IllegalArgumentException) { model.error=variantError(e) } }
        },ui.margin(8))
        form.addView(ui.label(getString(R.string.label_region_csc),12,ui.ink,true),ui.margin(12,6))
        val region=dropdown((store.devices().map { store.device(it).csc }+cscSuggestions()).distinct(),getString(R.string.hint_region_example),regionCode)
        region.setOnItemClickListener { _,_,_,_->region.setText(region.text.toString().substringBefore(" ·"),false) }
        val regionRow=ui.row();regionRow.addView(region,ui.weight());regionRow.addView(ui.icon("dropdown",getString(R.string.cd_show_region_choices)) { showChoices(region) },LinearLayout.LayoutParams(ui.dp(48),ui.dp(50)).apply { leftMargin=ui.dp(5) });form.addView(regionRow)
        form.addView(ui.action(getString(R.string.action_where_find_codes)) { help() },ui.margin(10))
        val scroll=ScrollView(this);scroll.addView(form)
        val dialog=dialogBuilder().setTitle(if(save) getString(R.string.action_add_device) else getString(R.string.action_choose_phone)).setView(scroll).setPositiveButton(if(save) getString(R.string.action_save_and_check) else getString(R.string.action_check),null).setNegativeButton(getString(R.string.action_cancel),null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            model.error=null;region.error=null
            val d=try { FirmwareCore.Device(model.text.toString(),region.text.toString().substringBefore(" ·")) } catch(e: IllegalArgumentException) { val (isCsc,msg)=deviceError(e); if(isCsc)region.error=msg else model.error=msg;return@setOnClickListener }
            modelCode=d.model;regionCode=d.csc;saveSelection();selected=store.result(d.key());if(save)store.saveDevice(d,true);dialog.dismiss();tab=0;render();checkDevice(d)
        } };dialog.show()
    }
    private fun help()=textDialog(getString(R.string.dialog_help_codes_title),getString(R.string.dialog_help_codes_body))
    private fun checkCurrent() { runCatching { FirmwareCore.Device(modelCode,regionCode) }.onSuccess { checkDevice(it) }.onFailure { searchDialog() } }
    private fun checkDevice(device: FirmwareCore.Device) {
        if(modelCode.isEmpty()) { modelCode=device.model;regionCode=device.csc;saveSelection() }
        runWork(getString(R.string.status_checking_device,device.model,device.csc),{
            val snapshot=store.fetch(device) { message->runOnUiThread { if(!isDestroyed)status.text=message } }
            if(!Thread.currentThread().isInterrupted)store.remember(snapshot)
            snapshot
        }) { value->checkFinished(value as JSONObject) }
    }
    private fun checkFinished(snapshot: JSONObject) {
        if("$modelCode:$regionCode"=="${snapshot.getString("model")}:${snapshot.getString("csc")}")selected=snapshot
        render();status.text=getString(R.string.status_check_complete,snapshot.getString("model"),snapshot.getString("csc"))
        if(listOf("test","official").none { snapshot.optJSONObject(it)?.optString("status")=="OK" })return
        if(!store.prefs.getBoolean("starCheckCompleted",false))store.prefs.edit().putBoolean("starCheckCompleted",true).putLong("starPromptDue",System.currentTimeMillis()+5000).apply()
        scheduleStarPrompt()
    }
    private fun scheduleStarPrompt() {
        starHandler.removeCallbacks(starPrompt)
        if(!resumed || !store.prefs.getBoolean("starCheckCompleted",false) || store.prefs.getBoolean("starPromptShown",false))return
        starHandler.postDelayed(starPrompt,maxOf(0,store.prefs.getLong("starPromptDue",0)-System.currentTimeMillis()))
    }
    private fun showStarPromptIfReady() {
        if(!resumed || isFinishing || isDestroyed || store.prefs.getBoolean("starPromptShown",false))return
        if(busy || visibleDialog?.isShowing==true) { starHandler.postDelayed(starPrompt,500);return }
        store.prefs.edit().putBoolean("starPromptShown",true).apply()
        dialogBuilder().setTitle(getString(R.string.star_prompt_title))
            .setMessage(getString(R.string.star_prompt_message))
            .setPositiveButton(getString(R.string.star_prompt_positive)) { _,_->open("https://github.com/haroon-ai1/FirmPulse") }
            .setNegativeButton(getString(R.string.star_prompt_negative),null).show()
    }
    override fun onResume() { super.onResume();resumed=true;scheduleStarPrompt() }
    override fun onPause() { resumed=false;starHandler.removeCallbacks(starPrompt);super.onPause() }
    private fun batch(keys: List<String>) {
        if(keys.isEmpty()) { toast(getString(R.string.toast_save_device_first));return }
        runWork(getString(R.string.status_checking_saved_devices),{
            var count=0
            for(key in keys) {
                if(Thread.currentThread().isInterrupted)break
                val d=store.device(key)
                runOnUiThread { if(!isDestroyed)status.text=getString(R.string.status_checking_progress,++count,keys.size,d.model,d.csc) }
                val snapshot=store.fetch(d);if(!Thread.currentThread().isInterrupted)store.remember(snapshot)
            };keys.size
        }) { selected=store.result("$modelCode:$regionCode") ?: selected;render();status.text=getString(R.string.status_saved_checks_complete) }
    }
    private fun saveCurrent() {
        val d=runCatching { FirmwareCore.Device(modelCode,regionCode) }.getOrNull() ?: run { searchDialog(true);return }
        store.saveDevice(d,true);WatchJob.schedule(this);toast(getString(R.string.toast_device_saved))
    }
    private fun compareDialog() {
        if(busy) { toast(getString(R.string.toast_wait_current_check));return }
        val form=ui.col().apply { setPadding(ui.dp(20),ui.dp(10),ui.dp(20),0) }
        val model=entryField(getString(R.string.hint_full_model),modelCode);val codes=entryField(getString(R.string.hint_region_codes_comma),regionCode)
        form.addView(ui.label(getString(R.string.compare_dialog_hint),13,ui.muted));form.addView(model,ui.margin(10));form.addView(codes,ui.margin(10))
        val dialog=dialogBuilder().setTitle(getString(R.string.action_compare_regions)).setView(form).setPositiveButton(getString(R.string.action_compare),null).setNegativeButton(getString(R.string.action_cancel),null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val values=codes.text.toString().split(Regex("[,\\s]+" )).filter { it.isNotBlank() }.distinct()
            if(values.isEmpty()||values.size>6) { codes.error=getString(R.string.error_compare_codes_count);return@setOnClickListener }
            val devices=try { values.map { FirmwareCore.Device(model.text.toString(),it) } } catch(e: IllegalArgumentException) { codes.error=deviceError(e).second;return@setOnClickListener }
            dialog.dismiss();runWork(getString(R.string.status_comparing_regions),{
                devices.mapIndexed { i,d->runOnUiThread { if(!isDestroyed)status.text=getString(R.string.status_comparing_progress,i+1,devices.size,d.csc) };store.fetch(d).also { if(!Thread.currentThread().isInterrupted)store.remember(it) } }
            }) { result->@Suppress("UNCHECKED_CAST") val snapshots=result as List<JSONObject>;showComparison(snapshots) }
        } };dialog.show()
    }
    private fun showComparison(snapshots: List<JSONObject>) {
        val notIdentified=getString(R.string.value_not_identified)
        val checkFailed=getString(R.string.value_check_failed)
        val report=buildString {
            append("${getString(R.string.compare_report_title)}\n${snapshots.first().optString("model")}\n\n")
            snapshots.forEach { snapshot->
                val released=snapshot.getJSONObject("official");val test=snapshot.getJSONObject("test")
                val releasedText=if(released.optString("status")=="OK") FirmwareCore.shortBuild(released.optString("latest")).ifEmpty { notIdentified } else checkFailed
                append("${snapshot.getString("csc")}\n${getString(R.string.compare_report_released,releasedText)}\n")
                val choice=store.choice(snapshot)
                val testText=if(test.optString("status")=="OK") if(choice.build.isEmpty()) notIdentified else FirmwareCore.shortBuild(choice.build)+" · "+choiceLabel(choice) else checkFailed
                append("${getString(R.string.compare_report_test,testText)}\n")
                bestNote(snapshot)?.let { append("${getString(R.string.compare_report_published_patch,it.optString("date"),it.optString("patch"))}\n") }
                append("${getString(R.string.compare_report_checked,date(snapshot.optLong("time")))}\n\n")
            }
            append(getString(R.string.compare_report_disclaimer))
        }
        val panel=ui.col().apply { setPadding(ui.dp(18),ui.dp(14),ui.dp(18),ui.dp(12));setBackgroundColor(ui.background) }
        panel.addView(ui.label(snapshots.first().getString("model"),18,ui.ink,true),ui.margin(0,12))
        val headings=ui.row();listOf(getString(R.string.compare_col_region),getString(R.string.compare_col_available),getString(R.string.compare_col_testing)).forEach { headings.addView(ui.label(it,12,ui.muted,true),ui.weight()) };panel.addView(headings,ui.margin(0,10))
        snapshots.forEach { snapshot->
            val card=ui.card(panel)
            val row=ui.row();row.addView(ui.label(snapshot.getString("csc"),16,ui.ink,true),ui.weight())
            val release=snapshot.getJSONObject("official")
            val available=if(release.optString("status")=="OK") FirmwareCore.shortBuild(release.optString("latest")).ifEmpty { getString(R.string.value_unknown) } else getString(R.string.value_failed)
            row.addView(ui.label(available,15,if(ui.dark) ui.mint else ui.mintInk,true),ui.weight())
            val test=snapshot.getJSONObject("test");val choice=store.choice(snapshot)
            row.addView(ui.label(if(test.optString("status")!="OK") getString(R.string.value_failed) else if(choice.build.isEmpty()) getString(R.string.value_unknown) else FirmwareCore.shortBuild(choice.build),15,ui.blueInk,true),ui.weight());card.addView(row)
            if(test.optString("status")=="OK"&&choice.build.isNotEmpty())card.addView(ui.label(getString(R.string.compare_testing_label,choiceLabel(choice)),11,ui.muted),ui.margin(6))
            bestNote(snapshot)?.let { card.addView(ui.label(getString(R.string.compare_published_patch,it.optString("date"),it.optString("patch")),11,ui.muted),ui.margin(7)) }
        }
        panel.addView(ui.label(getString(R.string.compare_footer_disclaimer),12,ui.muted))
        val scroll=ScrollView(this).apply { addView(panel) }
        dialogBuilder().setTitle(getString(R.string.dialog_region_comparison)).setView(scroll).setPositiveButton(getString(R.string.action_close),null)
            .setNeutralButton(getString(R.string.action_share)) { _,_->shareText(report) }
            .setNegativeButton(getString(R.string.action_save_devices)) { _,_->snapshots.forEach { store.saveDevice(FirmwareCore.Device(it.getString("model"),it.getString("csc"))) };render();toast(getString(R.string.toast_compared_saved)) }.show()
        selected=store.result("$modelCode:$regionCode") ?: selected
    }
    private fun runWork(message: String,task: ()->Any,done: (Any)->Unit) {
        if(busy) { toast(getString(R.string.toast_wait_current_check_finish));return }
        busy=true;status.text=message;progress.visibility=View.VISIBLE
        job=worker.submit {
            try {
                val value=task()
                if(!Thread.currentThread().isInterrupted)runOnUiThread { if(!isDestroyed&&!isFinishing) { busy=false;progress.visibility=View.GONE;updateStatus();done(value) } }
            } catch(error: Exception) { if(!Thread.currentThread().isInterrupted)runOnUiThread { if(!isDestroyed&&!isFinishing) { busy=false;progress.visibility=View.GONE;status.text=getString(R.string.status_could_not_finish);textDialog(getString(R.string.dialog_check_interrupted),error.message.orEmpty().take(250)) } } }
        }
    }
    private fun report(snapshot: JSONObject)=buildString {
        append("${getString(R.string.app_name)} ${FirmwareCore.CLIENT_VERSION}\n${snapshot.getString("model")} / ${snapshot.getString("csc")}\n${getString(R.string.checked_time,date(snapshot.optLong("time")))}\n${getString(R.string.report_matching_methods)}\n")
        if(snapshot.getString("model").startsWith("SM-S"))append("${getString(R.string.details_s_series)}\n")
        olderReason(snapshot,store.choice(snapshot).build).takeIf { it.isNotEmpty() }?.let { append("${getString(R.string.report_older_build,it)}\n") }
        for(name in listOf("test","official")) {
            val data=snapshot.getJSONObject(name)
            val listStatus=if(name=="test") getString(R.string.report_test_list_status,data.optString("status")) else getString(R.string.report_released_list_status,data.optString("status"))
            append("\n$listStatus\n${getString(R.string.report_samsung_latest,data.optString("latest").ifEmpty { getString(R.string.value_empty) })}\n${getString(R.string.report_android,data.optString("android").ifEmpty { getString(R.string.value_not_stated) })}\n")
            if(name=="test") { val choice=store.choice(snapshot);append("${getString(R.string.report_displayed_result,choiceLabel(choice))}\n${getString(R.string.report_build,choice.build.ifEmpty { getString(R.string.value_not_identified) })}\n${choiceExplanation(choice)}\n") }
            val entries=store.feed(data).previous;val matches=store.matches(snapshot)
            entries.forEach { value->append("$value\n");val matched=matches[value.lowercase()].orEmpty();if(FirmwareCore.matchesCandidate(value,matched))append("${getString(R.string.report_matched_name,matched)}\n") }
            append("${getString(R.string.report_source,data.optString("source"))}\n")
        }
        bestNote(snapshot)?.let { append("\n${noteText(it)}\n") }
        append("\n${getString(R.string.report_disclaimer)}")
    }
    private fun exportResults() {
        val snapshot=selected ?: return
        choose(getString(R.string.dialog_export_title),listOf(getString(R.string.export_json),getString(R.string.export_csv))) { i ->
            if(i==0) createDocument("FirmPulse-${snapshot.getString("model")}-${snapshot.getString("csc")}.json","application/json",snapshot.toString(2).toByteArray())
            else {
                fun csv(value: String)="\""+value.replace("\"","\"\"")+"\""
                val test=store.feed(snapshot.getJSONObject("test"));val matches=store.matches(snapshot)
                val rows=buildString { append("model,csc,entry,matched_build,already_released,first_observed\r\n");(listOf(test.latest)+test.previous).filter { it.isNotEmpty() }.distinct().forEach { value->val match=matches[value.lowercase()].orEmpty().takeIf { FirmwareCore.matchesCandidate(value,it) }.orEmpty();val build=match.ifEmpty { if(FirmwareCore.isHash(value)) "" else value };val seen=snapshot.optJSONObject("firstSeen")?.optLong(value,0)?:0;append(listOf(snapshot.getString("model"),snapshot.getString("csc"),value,match,if(build.isNotEmpty()&&FirmwareCore.isReleasedBuild(build,store.official(snapshot))) "yes" else "unconfirmed",if(seen>0)date(seen) else "").joinToString(",") { csv(it) });append("\r\n") } }
                createDocument("FirmPulse-test-entries.csv","text/csv",rows.toByteArray())
            }
        }
    }
    private var pendingExport: ByteArray?=null
    private fun createDocument(name: String,type: String,data: ByteArray) {
        pendingExport=data
        File(cacheDir,"pending-export.bin").writeBytes(data)
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE);this.type=type;putExtra(Intent.EXTRA_TITLE,name) },43)
    }
    private fun exportBookmarks()=createDocument("FirmPulse-saved-devices.json","application/json",store.exportBookmarks().toByteArray())
    override fun onActivityResult(request: Int,result: Int,data: Intent?) {
        super.onActivityResult(request,result,data)
        if(request==43) {
            val pending=File(cacheDir,"pending-export.bin")
            val bytes=pendingExport ?: pending.takeIf { it.isFile }?.readBytes();pendingExport=null
            if(result==RESULT_OK && data?.data!=null && bytes!=null)runWork(getString(R.string.status_saving_file),{
                contentResolver.openOutputStream(data.data!!,"wt")!!.use { it.write(bytes) };pending.delete();true
            }) { toast(getString(R.string.toast_file_saved)) } else pending.delete()
        }
        if(request==42 && result==RESULT_OK && data?.data!=null)runWork(getString(R.string.status_reading_saved_devices),{
            val input=contentResolver.openInputStream(data.data!!) ?: error(getString(R.string.error_file_unavailable))
            val bytes=input.use { stream ->
                val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true) { val count=stream.read(buffer);if(count<0)break;require(output.size()+count<=1048576) { getString(R.string.error_backup_too_large) };output.write(buffer,0,count) };output.toByteArray()
            }
            store.importBookmarks(bytes.toString(Charsets.UTF_8))
        }) { count->WatchJob.schedule(this);render();toast(getString(R.string.toast_devices_imported,count as Int)) }
    }
    private fun shareText(text: String) {
        val send=Intent(Intent.ACTION_SEND).apply { type="text/plain" }
        if(text.length<=100000)send.putExtra(Intent.EXTRA_TEXT,text) else {
            val directory=File(cacheDir,"shares").apply { mkdirs() };val file=File(directory,"FirmPulse-report-${System.currentTimeMillis()}.txt");file.writeText(text)
            val uri=Uri.parse("content://$packageName.share/${file.name}");send.putExtra(Intent.EXTRA_STREAM,uri);send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);send.clipData=ClipData.newUri(contentResolver,getString(R.string.clip_firmpulse_report),uri)
        }
        startActivity(Intent.createChooser(send,getString(R.string.chooser_share_result)))
    }
    private fun shareCard(testBuildOverride: String="") {
        val snapshot=selected ?: return
        val bitmap=Bitmap.createBitmap(1080,1440,Bitmap.Config.ARGB_8888);val canvas=Canvas(bitmap)
        val background=Paint(Paint.ANTI_ALIAS_FLAG).apply { shader=LinearGradient(0f,0f,1080f,1440f,intArrayOf(Color.rgb(9,23,44),Color.rgb(17,49,86)),null,Shader.TileMode.CLAMP) };canvas.drawRect(0f,0f,1080f,1440f,background)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(value: String,y: Float,size: Float,color: Int=Color.WHITE,bold: Boolean=false) {
            paint.shader=null;paint.color=color;paint.textSize=size;paint.typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
            while(paint.measureText(value)>952f && paint.textSize>18f)paint.textSize-=1f
            canvas.drawText(value,64f,y,paint)
        }
        fun box(top: Float,bottom: Float,tint: Int) { paint.shader=null;paint.color=tint;canvas.drawRoundRect(48f,top,1032f,bottom,28f,28f,paint) }
        fun fullBuild(value: String,y: Float) {
            value.split("/").take(3).forEachIndexed { index,part->if(part.isNotEmpty())text(part,y+index*34f,26f,Color.rgb(209,224,242)) }
        }
        val choice=store.choice(snapshot);val info=store.summary(snapshot)
        val build=testBuildOverride.ifEmpty { info.betaClue.ifEmpty { choice.build } }
        val test=snapshot.getJSONObject("test");val released=snapshot.getJSONObject("official")
        val testOk=test.optString("status")=="OK";val releasedOk=released.optString("status")=="OK"
        val beta=FirmwareCore.isBetaStyle(build)
        val notSupplied=getString(R.string.card_not_supplied)
        text(getString(R.string.app_name),108f,56f,Color.rgb(144,199,255),true)
        text("${snapshot.getString("model")} / ${snapshot.getString("csc")}",165f,30f)
        box(205f,740f,Color.rgb(28,66,112))
        text(if(beta) getString(R.string.card_beta_test_build) else getString(R.string.card_test_build),262f,25f,Color.rgb(153,205,255),true)
        text(if(!testOk) getString(R.string.card_check_unavailable) else if(build.isEmpty()) getString(R.string.value_not_identified) else FirmwareCore.shortBuild(build).ifEmpty { FirmwareCore.ap(build) },349f,61f,Color.WHITE,true)
        val cardStatus=if(!testOk) getString(R.string.card_could_not_check_list) else if(build.isEmpty()) getString(R.string.test_latest_unavailable) else if(choice.published&&choice.build==build) getString(R.string.card_listed_latest_field) else getString(R.string.card_candidate_unconfirmed)
        text(cardStatus,399f,27f,Color.rgb(195,218,246));if(testOk)fullBuild(build,447f)
        val old=testOk&&olderReason(snapshot,build).isNotEmpty()
        if(old)text(getString(R.string.card_older_build),573f,27f,Color.rgb(255,214,157),true)
        val month=if(testOk)formatCodeMonth(build) else ""
        text(if(month.isEmpty()) getString(R.string.card_month_not_identified) else getString(R.string.card_month_value,month),622f,25f,Color.rgb(195,218,246))
        val notes=snapshot.optJSONObject("notes")?.optJSONArray("releases") ?: JSONArray()
        val testDate=(0 until notes.length()).mapNotNull { notes.optJSONObject(it) }.firstOrNull { it.optString("build")==FirmwareCore.ap(build) }?.optString("date").orEmpty()
        text(getString(R.string.card_published_date,testDate.ifEmpty { notSupplied }),668f,25f,Color.rgb(195,218,246))
        text(getString(R.string.card_month_disclaimer),706f,22f,Color.rgb(171,197,229))
        box(765f,1170f,Color.rgb(24,76,57))
        text(getString(R.string.pill_latest_available),822f,25f,Color.rgb(181,247,206),true)
        val available=released.optString("latest")
        text(if(!releasedOk) getString(R.string.card_check_unavailable) else FirmwareCore.shortBuild(available).ifEmpty { getString(R.string.value_not_identified) },901f,57f,Color.WHITE,true)
        if(releasedOk)fullBuild(available,952f)
        val note=bestNote(snapshot)
        text(getString(R.string.card_published_short,note?.optString("date").orEmpty().ifEmpty { notSupplied }),1084f,25f,Color.rgb(197,237,216))
        text(getString(R.string.card_patch_short,note?.optString("patch").orEmpty().ifEmpty { notSupplied }),1127f,25f,Color.rgb(197,237,216))
        text(getString(R.string.checked_time,date(snapshot.optLong("time"))),1224f,25f,Color.rgb(180,203,235))
        text(if(snapshot.getString("model").startsWith("SM-S")) getString(R.string.card_s_series_disclaimer) else getString(R.string.card_footer_disclaimer),1273f,24f,Color.rgb(180,203,235))
        text("github.com/haroon-ai1/FirmPulse",1325f,26f,Color.rgb(156,204,255))
        text(getString(R.string.card_developed_by),1378f,24f,Color.rgb(180,203,235))
        val directory=File(cacheDir,"shares").apply { mkdirs() }
        val file=File(directory,"FirmPulse-${System.currentTimeMillis()}.png");file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
        val uri=Uri.parse("content://$packageName.share/${file.name}")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type="image/png";putExtra(Intent.EXTRA_STREAM,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);clipData=ClipData.newUri(contentResolver,getString(R.string.clip_firmpulse_result),uri) },getString(R.string.chooser_share_card)))
    }
    private fun dialogBuilder()=object : AlertDialog.Builder(this,if(ui.dark) R.style.PulseDialogDark else R.style.PulseDialogLight) {
        override fun create(): AlertDialog = super.create().also { dialog->
            visibleDialog=dialog
            dialog.window?.setBackgroundDrawableResource(if(ui.dark) R.drawable.bg_dialog_dark else R.drawable.bg_dialog_light)
            dialog.window?.setWindowAnimations(if(PulseMotion.enabled(this@MainActivity)) R.style.PulseDialogMotion else 0)
        }
    }
    private fun textDialog(title: String,text: String) {
        val view=ui.label(text,14).apply { setPadding(ui.dp(20),ui.dp(16),ui.dp(20),ui.dp(16));setTextIsSelectable(true) }
        val scroll=ScrollView(this).apply { addView(view);setBackgroundColor(ui.background) }
        dialogBuilder().setTitle(title).setView(scroll).setPositiveButton(getString(R.string.action_close),null)
            .setNeutralButton(getString(R.string.action_copy)) { _,_->(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(title,text));toast(getString(R.string.toast_copied)) }
            .setNegativeButton(getString(R.string.action_share)) { _,_->shareText(text) }.show()
    }
    private fun choose(title: String,values: List<String>,picked: (Int)->Unit) { dialogBuilder().setTitle(title).setItems(values.toTypedArray()) { _,i->picked(i) }.setNegativeButton(getString(R.string.action_cancel),null).show() }
    private fun confirm(title: String,message: String,action: ()->Unit) { if(busy) { toast(getString(R.string.toast_wait_current_check));return };dialogBuilder().setTitle(title).setMessage(message).setPositiveButton(getString(R.string.action_continue)) { _,_->action() }.setNegativeButton(getString(R.string.action_cancel),null).show() }
    private fun open(url: String) { if(!url.startsWith("https://")) { toast(getString(R.string.toast_no_source));return };runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }.onFailure { toast(getString(R.string.toast_no_browser)) } }
    private fun openNotificationSettings() { startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName)) }
    override fun onRequestPermissionsResult(code: Int,permissions: Array<out String>,results: IntArray) { super.onRequestPermissionsResult(code,permissions,results);if(code==31) { val granted=results.firstOrNull()==PackageManager.PERMISSION_GRANTED;store.prefs.edit().putBoolean("alerts",granted).apply();WatchJob.schedule(this);render();if(!granted)toast(getString(R.string.toast_alerts_off_settings)) } }
    private fun toast(message: String)=Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun shortTime(time: Long)=DateFormat.getTimeInstance(DateFormat.SHORT,activeLocale()).format(Date(time))
    private fun date(time: Long)=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT,activeLocale()).format(Date(time))
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out);out.putString("model",modelCode);out.putString("csc",regionCode);out.putInt("tab",tab);out.putInt("activityMode",activityMode);out.putInt("toolsFilter",toolsFilter);out.putString("query",query);selected?.toString()?.takeIf { it.length<150000 }?.let { out.putString("selected",it) } }
    override fun onDestroy() { starHandler.removeCallbacks(starPrompt);job?.cancel(true);worker.shutdownNow();super.onDestroy() }
}
