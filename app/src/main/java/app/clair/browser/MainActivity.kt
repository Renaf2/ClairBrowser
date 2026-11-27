package app.clair.browser

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.util.Patterns
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.URLUtil
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.preference.PreferenceManager
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), ExtensionManager.Host {

    private lateinit var main: LinearLayout
    private lateinit var bar: View
    private lateinit var urlField: EditText
    private lateinit var menuButton: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var geckoView: GeckoView
    private lateinit var popupOverlay: FrameLayout
    private lateinit var popupCard: FrameLayout
    private lateinit var popupView: GeckoView
    private lateinit var prefs: SharedPreferences
    private lateinit var runtime: GeckoRuntime
    private lateinit var session: GeckoSession
    private lateinit var extensions: ExtensionManager

    private var atHome = true
    private var currentUrl: String? = null
    private var canGoBack = false
    private var canGoForward = false
    private var loading = false
    private var pageFinished = false
    private var desktopMode = false
    private var blockPopups = true
    private var blockRedirects = true
    private var ublockWarned = false

    private val io = Executors.newSingleThreadExecutor()

    private var pendingFile: Pair<PromptDelegate.FilePrompt, GeckoResult<PromptDelegate.PromptResponse>>? = null
    private val fileLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val (prompt, future) = pendingFile ?: return@registerForActivityResult
            pendingFile = null
            val data = result.data
            val uris = ArrayList<Uri>()
            if (result.resultCode == RESULT_OK && data != null) {
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
            }
            val response = when {
                uris.isEmpty() -> prompt.dismiss()
                prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE ->
                    prompt.confirm(this, uris.toTypedArray())
                else -> prompt.confirm(this, uris[0])
            }
            future.complete(response)
        }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                popupOverlay.visibility == View.VISIBLE -> hidePopup()
                urlField.hasFocus() -> main.requestFocus()
                !atHome && canGoBack -> session.goBack()
                !atHome -> showHome()
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
    }

    // ------------------------------------------------------------------ cycle de vie

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        runtime = (application as ClairApp).runtime

        main = findViewById(R.id.main)
        bar = findViewById(R.id.bar)
        urlField = findViewById(R.id.url_field)
        menuButton = findViewById(R.id.menu_button)
        progress = findViewById(R.id.progress)
        geckoView = findViewById(R.id.gecko_view)
        popupOverlay = findViewById(R.id.popup_overlay)
        popupCard = findViewById(R.id.popup_card)
        popupView = findViewById(R.id.popup_view)
        // Le popup est dessiné par-dessus un fond opaque : une TextureView s'affiche, pas une SurfaceView.
        popupView.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)

        ViewCompat.setOnApplyWindowInsetsListener(main) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }

        setupSession()
        setupUrlField()
        menuButton.setOnClickListener { showMenu() }
        popupOverlay.setOnClickListener { hidePopup() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        extensions = ExtensionManager(this, runtime, this)
        extensions.tabSession = session
        if (!ClairApp.SKIP_EXTENSION) extensions.install()

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        session.setActive(true)
        extensions.setActiveTab(session, true)
    }

    override fun onStop() {
        session.setActive(false)
        extensions.setActiveTab(session, false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        applySettings()
    }

    override fun onDestroy() {
        if (isFinishing && prefs.getBoolean(Prefs.CLEAR_ON_EXIT, false)) {
            DataCleaner.clearAll(runtime)
        }
        hidePopup()
        geckoView.releaseSession()
        session.close()
        io.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ session Gecko

    private fun setupSession() {
        session = GeckoSession()
        session.setContentDelegate(contentDelegate)
        session.setNavigationDelegate(navigationDelegate)
        session.setProgressDelegate(progressDelegate)
        session.setPromptDelegate(promptDelegate)
        session.setPermissionDelegate(permissionDelegate)
        session.open(runtime)
        geckoView.setSession(session)
        // Charger une page dès le départ : une session ouverte sans rien charger peut instabiliser Gecko.
        session.load(GeckoSession.Loader().uri("about:blank"))
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean
        ) {
            currentUrl = url
            if (url == null || url == "about:blank") {
                if (!atHome) showHome(loadBlank = false)
            } else {
                showUrl(url)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            this@MainActivity.canGoBack = canGoBack
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            this@MainActivity.canGoForward = canGoForward
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny>? {
            val allow = GeckoResult.fromValue(AllowOrDeny.ALLOW)
            val deny = GeckoResult.fromValue(AllowOrDeny.DENY)
            if (request.isDirectNavigation) return allow

            val uri = Uri.parse(request.uri)
            val scheme = uri.scheme?.lowercase()

            // intent:, market:, etc. : une page ne peut jamais ouvrir une autre application.
            if (scheme !in ALLOWED_SCHEMES) {
                if (request.hasUserGesture && (scheme == "mailto" || scheme == "tel")) openExternal(uri)
                return deny
            }

            // Nouvelle fenêtre / nouvel onglet demandé : jamais de fenêtre.
            // Un vrai clic charge la page ici ; sans clic, c'est un pop-up : refusé.
            if (request.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) {
                if (request.hasUserGesture || !blockPopups) {
                    runOnUiThread { loadUrl(request.uri) }
                }
                return deny
            }

            // Redirection automatique vers un autre site, sans geste de l'utilisateur.
            if (blockRedirects && pageFinished && !request.hasUserGesture && !request.isRedirect) {
                val from = request.triggerUri?.let { Uri.parse(it).host }
                val to = uri.host
                if (from != null && to != null && baseDomain(from) != baseDomain(to)) return deny
            }
            return allow
        }

        /** Jamais de nouvelle session : toute demande de fenêtre est refusée. */
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? = null

        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: org.mozilla.geckoview.WebRequestError
        ): GeckoResult<String>? {
            val shown = TextUtils.htmlEncode(uri.orEmpty())
            val html = """
                <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>
                :root{color-scheme:light dark}
                body{font-family:sans-serif;margin:0;padding:32px 24px;line-height:1.5}
                h1{font-size:1.25rem;margin:0 0 12px}
                p{margin:0 0 12px;opacity:.75;word-break:break-word}
                a{color:#2563eb}
                </style></head><body>
                <h1>Impossible d’afficher la page</h1>
                <p>$shown</p>
                <p><a href="$shown">Réessayer</a></p>
                </body></html>
            """.trimIndent()
            return GeckoResult.fromValue("data:text/html;charset=utf-8," + Uri.encode(html))
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            loading = true
            pageFinished = false
            progress.progress = 0
            progress.visibility = View.VISIBLE
        }

        override fun onProgressChange(session: GeckoSession, progressValue: Int) {
            progress.progress = progressValue
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            loading = false
            pageFinished = true
            progress.visibility = View.GONE
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            saveDownload(response)
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            bar.visibility = if (fullScreen) View.GONE else View.VISIBLE
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (fullScreen) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onCloseRequest(session: GeckoSession) {
            showHome()
        }

        override fun onCrash(session: GeckoSession) = recover()
        override fun onKill(session: GeckoSession) = recover()
    }

    private fun recover() {
        Toast.makeText(this, R.string.engine_crashed, Toast.LENGTH_SHORT).show()
        if (!session.isOpen) session.open(runtime)
        currentUrl?.takeIf { !atHome }?.let { session.loadUri(it) }
    }

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        // Localisation, notifications, caméra, micro, etc. : toujours refusés, sans question.
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int>? =
            GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback
        ) = callback.reject()

        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: GeckoSession.PermissionDelegate.Callback
        ) = callback.reject()
    }

    // ------------------------------------------------------------------ dialogues de page

    private val promptDelegate = object : PromptDelegate {

        override fun onPopupPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.PopupPrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))

        override fun onAlertPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.AlertPrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? {
            val future = GeckoResult<PromptDelegate.PromptResponse>()
            AlertDialog.Builder(this@MainActivity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok) { _, _ -> future.complete(prompt.dismiss()) }
                .setOnCancelListener { future.complete(prompt.dismiss()) }
                .show()
            return future
        }

        override fun onButtonPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.ButtonPrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? {
            val future = GeckoResult<PromptDelegate.PromptResponse>()
            AlertDialog.Builder(this@MainActivity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    future.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE))
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    future.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE))
                }
                .setOnCancelListener { future.complete(prompt.dismiss()) }
                .show()
            return future
        }

        override fun onTextPrompt(
            session: GeckoSession,
            prompt: PromptDelegate.TextPrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? {
            val future = GeckoResult<PromptDelegate.PromptResponse>()
            val input = EditText(this@MainActivity).apply {
                inputType = InputType.TYPE_CLASS_TEXT
                setText(prompt.defaultValue.orEmpty())
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    future.complete(prompt.confirm(input.text.toString()))
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> future.complete(prompt.dismiss()) }
                .setOnCancelListener { future.complete(prompt.dismiss()) }
                .show()
            return future
        }

        /** Listes déroulantes (<select>) et menus. */
        override fun onChoicePrompt(
            session: GeckoSession,
            prompt: PromptDelegate.ChoicePrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? {
            val future = GeckoResult<PromptDelegate.PromptResponse>()
            val choices = flatten(prompt.choices)
            val labels = choices.map { it.label }.toTypedArray()
            val builder = AlertDialog.Builder(this@MainActivity).setTitle(prompt.title)

            if (prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
                val checked = BooleanArray(choices.size) { choices[it].selected }
                builder.setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }.setPositiveButton(android.R.string.ok) { _, _ ->
                    val ids = choices.filterIndexed { i, _ -> checked[i] }.map { it.id }.toTypedArray()
                    future.complete(prompt.confirm(ids))
                }.setNegativeButton(android.R.string.cancel) { _, _ -> future.complete(prompt.dismiss()) }
            } else {
                builder.setItems(labels) { _, which ->
                    future.complete(prompt.confirm(choices[which].id))
                }
            }
            builder.setOnCancelListener { future.complete(prompt.dismiss()) }.show()
            return future
        }

        override fun onFilePrompt(
            session: GeckoSession,
            prompt: PromptDelegate.FilePrompt
        ): GeckoResult<PromptDelegate.PromptResponse>? {
            val future = GeckoResult<PromptDelegate.PromptResponse>()
            pendingFile?.second?.complete(pendingFile?.first?.dismiss())
            pendingFile = prompt to future

            val mimes = prompt.mimeTypes?.filter { it.contains('/') }.orEmpty()
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (mimes.size == 1) mimes[0] else "*/*"
                if (mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
                putExtra(
                    Intent.EXTRA_ALLOW_MULTIPLE,
                    prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE
                )
            }
            try {
                fileLauncher.launch(intent)
            } catch (e: ActivityNotFoundException) {
                pendingFile = null
                future.complete(prompt.dismiss())
            }
            return future
        }
    }

    private fun flatten(choices: Array<PromptDelegate.ChoicePrompt.Choice>): List<PromptDelegate.ChoicePrompt.Choice> {
        val out = ArrayList<PromptDelegate.ChoicePrompt.Choice>()
        for (c in choices) {
            val items = c.items
            if (items != null) out.addAll(flatten(items)) else if (!c.separator && !c.disabled) out.add(c)
        }
        return out
    }

    // ------------------------------------------------------------------ extension (uBlock Origin)

    override fun showPopup(popup: GeckoSession) {
        runOnUiThread {
            popup.setContentDelegate(object : GeckoSession.ContentDelegate {
                override fun onCloseRequest(session: GeckoSession) = hidePopup()
                override fun onFirstContentfulPaint(session: GeckoSession) {
                    android.util.Log.i("ClairUBO", "popup : premier affichage")
                }
            })
            popup.setActive(true)
            val dm = resources.displayMetrics
            val lp = popupCard.layoutParams
            lp.width = minOf((360 * dm.density).toInt(), dm.widthPixels - (24 * dm.density).toInt())
            lp.height = minOf((520 * dm.density).toInt(), dm.heightPixels - (96 * dm.density).toInt())
            popupCard.layoutParams = lp

            hidePopup()
            popupOverlay.visibility = View.VISIBLE
            popupView.setSession(popup)
            // Selon la version de GeckoView, la session de popup est ouverte par le moteur ou non.
            popupOverlay.post { if (!popup.isOpen) popup.open(runtime) }
        }
    }

    private fun hidePopup() {
        if (popupOverlay.visibility != View.VISIBLE && popupView.session == null) return
        popupOverlay.visibility = View.GONE
        popupView.releaseSession()?.close()
    }

    override fun openInCurrentTab(url: String) {
        runOnUiThread {
            hidePopup()
            loadUrl(url)
        }
    }

    override fun onUblockMissing() {
        runOnUiThread {
            if (!ublockWarned) {
                ublockWarned = true
                Toast.makeText(this, R.string.ublock_missing, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onUblockReady() {}

    // ------------------------------------------------------------------ barre d'adresse

    private fun setupUrlField() {
        urlField.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                openInput(v.text.toString())
                true
            } else false
        }
        urlField.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                val current = currentUrl
                urlField.setText(
                    if (atHome || current == null || current.startsWith("data:")) "" else current
                )
                urlField.post { urlField.selectAll() }
            } else {
                hideKeyboard()
                showUrl(currentUrl)
            }
        }
    }

    private fun showUrl(url: String?) {
        if (urlField.hasFocus()) return
        val hidden = atHome || url == null || url == "about:blank" || url.startsWith("data:")
        urlField.setText(if (hidden) "" else url!!.removePrefix("https://").removeSuffix("/"))
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlField.windowToken, 0)
    }

    private fun toUrl(input: String): String {
        val lower = input.lowercase()
        return when {
            lower.startsWith("https://") || lower.startsWith("http://") -> input
            !input.contains(' ') &&
                (input.contains('.') || lower.startsWith("localhost")) &&
                Patterns.WEB_URL.matcher(input).matches() -> "https://$input"
            else -> Prefs.searchUrl(prefs.getString(Prefs.SEARCH_ENGINE, "duckduckgo")) + Uri.encode(input)
        }
    }

    private fun openInput(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) return
        loadUrl(toUrl(input))
        main.requestFocus()
    }

    private fun loadUrl(url: String) {
        atHome = false
        geckoView.visibility = View.VISIBLE
        session.load(GeckoSession.Loader().uri(url))
        currentUrl = url
        showUrl(url)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (data.scheme == "http" || data.scheme == "https") openInput(data.toString())
    }

    private fun showHome(loadBlank: Boolean = true) {
        atHome = true
        geckoView.visibility = View.INVISIBLE
        progress.visibility = View.GONE
        urlField.setText("")
        if (loadBlank) session.loadUri("about:blank")
    }

    // ------------------------------------------------------------------ menu

    private fun showMenu() {
        val pm = PopupMenu(this, menuButton)
        pm.menuInflater.inflate(R.menu.menu_main, pm.menu)
        val badge = extensions.badgeText?.takeIf { it.isNotBlank() } ?: getString(R.string.blocked_none)
        pm.menu.findItem(R.id.action_blocked).title = getString(R.string.blocked_count, badge)
        pm.menu.findItem(R.id.action_back).isEnabled = !atHome
        pm.menu.findItem(R.id.action_forward).isEnabled = !atHome && canGoForward
        pm.menu.findItem(R.id.action_reload).apply {
            isEnabled = !atHome
            setTitle(if (loading) R.string.menu_stop else R.string.menu_reload)
        }
        pm.menu.findItem(R.id.action_desktop).isChecked = desktopMode

        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_ublock -> if (!extensions.clickToolbarIcon()) onUblockMissing()
                R.id.action_back -> if (canGoBack) session.goBack() else showHome()
                R.id.action_forward -> session.goForward()
                R.id.action_reload -> if (loading) session.stop() else session.reload()
                R.id.action_home -> showHome()
                R.id.action_desktop -> {
                    desktopMode = !item.isChecked
                    applyDesktopMode()
                    if (!atHome) session.reload()
                }
                R.id.action_share -> share()
                R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        pm.show()
    }

    private fun share() {
        val url = currentUrl?.takeIf { !atHome && it != "about:blank" && !it.startsWith("data:") } ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share_title)))
    }

    // ------------------------------------------------------------------ réglages

    private fun applySettings() {
        blockPopups = prefs.getBoolean(Prefs.BLOCK_POPUPS, true)
        blockRedirects = prefs.getBoolean(Prefs.BLOCK_REDIRECTS, true)

        if (ClairApp.SAFE_MODE) {
            applyBarPosition(prefs.getBoolean(Prefs.BAR_BOTTOM, false))
            return
        }
        val s = runtime.settings
        s.setJavaScriptEnabled(prefs.getBoolean(Prefs.JAVASCRIPT, true))
        s.setAutomaticFontSizeAdjustment(false)
        s.setFontSizeFactor((prefs.getString(Prefs.TEXT_SIZE, "100")?.toIntOrNull() ?: 100) / 100f)
        s.setPreferredColorScheme(
            when (prefs.getString(Prefs.THEME, "system")) {
                "light" -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                "dark" -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
                else -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
            }
        )
        s.setAllowInsecureConnections(
            if (prefs.getBoolean(Prefs.HTTPS_ONLY, true)) GeckoRuntimeSettings.HTTPS_ONLY
            else GeckoRuntimeSettings.ALLOW_ALL
        )
        s.contentBlocking.setCookieBehavior(
            if (prefs.getBoolean(Prefs.BLOCK_TP_COOKIES, true))
                org.mozilla.geckoview.ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY
            else org.mozilla.geckoview.ContentBlocking.CookieBehavior.ACCEPT_ALL
        )
        applyBarPosition(prefs.getBoolean(Prefs.BAR_BOTTOM, false))
    }

    private fun applyDesktopMode() {
        session.settings.setUserAgentMode(
            if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        session.settings.setViewportMode(
            if (desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
    }

    private fun applyBarPosition(bottom: Boolean) {
        val isBottom = main.indexOfChild(bar) > main.indexOfChild(geckoView)
        if (bottom == isBottom) return
        main.removeView(bar)
        main.removeView(progress)
        if (bottom) {
            main.addView(progress)
            main.addView(bar)
        } else {
            main.addView(bar, 0)
            main.addView(progress, 1)
        }
    }

    // ------------------------------------------------------------------ utilitaires

    /** Enregistre le fichier dans Téléchargements (MediaStore : aucune permission de stockage requise). */
    private fun saveDownload(response: WebResponse) {
        val headers = response.headers
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        val mime = header("Content-Type")?.substringBefore(';')?.trim()
        val name = URLUtil.guessFileName(response.uri, header("Content-Disposition"), mime)
        val body = response.body ?: return

        Toast.makeText(this, getString(R.string.download_started, name), Toast.LENGTH_SHORT).show()
        io.execute {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    if (mime != null) put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@execute
                resolver.openOutputStream(target)?.use { out -> body.use { it.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(target, values, null, null)
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.download_started, "✗ $name"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
        }
    }

    /** Domaine « de base » (approximation sans liste des suffixes publics). */
    private fun baseDomain(host: String?): String {
        val h = host?.lowercase() ?: return ""
        val parts = h.split('.')
        if (parts.size <= 2) return h
        val second = parts[parts.size - 2]
        val twoLevel = parts.last().length == 2 &&
            second in setOf("co", "com", "org", "net", "gov", "ac", "edu")
        return parts.takeLast(if (twoLevel) 3 else 2).joinToString(".")
    }

    private companion object {
        val ALLOWED_SCHEMES = setOf("http", "https", "about", "data", "blob", "moz-extension")
    }
}
