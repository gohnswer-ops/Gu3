package com.ghostcaffee.app

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/** Native Android host for the Ghost Caffee 7.7.6 WebView application. */
class MainActivity : android.app.Activity() {
    companion object {
        private const val REQ_NOTIFICATIONS = 5101
        private const val REQ_FILE_CHOOSER = 5102
        private const val REQ_MEDIA = 5103
        private const val REQ_LOCATION = 5104
        private const val CHANNEL_ID = "ghostcaffee_messages_silent_v2"
        private const val ASSET_HOST = "appassets.androidplatform.net"
        private const val START_URL = "https://$ASSET_HOST/assets/index.html"
    }

    private var webView: WebView? = null
    private lateinit var assetLoader: WebViewAssetLoader
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    @Volatile private var trustedMainFrame = false
    @Volatile private var notificationPermissionPending = false
    private var lastBackPress = 0L
    private var pendingChatId = ""
    private var webPageReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSystemBars()
        createNotificationChannel()
        pendingChatId = getChatId(intent)

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        configureServiceWorkerAssetAccess()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(43, 26, 17)) }
        val browser = WebView(this).apply {
            setBackgroundColor(Color.rgb(23, 16, 12))
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        webView = browser
        root.addView(browser, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val statusScrim = View(this).apply { setBackgroundColor(Color.rgb(43, 26, 17)) }
        root.addView(statusScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP
        ))
        val navigationScrim = View(this).apply { setBackgroundColor(Color.rgb(18, 12, 8)) }
        root.addView(navigationScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM
        ))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            browser.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))

            (statusScrim.layoutParams as FrameLayout.LayoutParams).also {
                it.height = bars.top
                statusScrim.layoutParams = it
            }
            statusScrim.visibility = if (bars.top > 0) View.VISIBLE else View.GONE

            (navigationScrim.layoutParams as FrameLayout.LayoutParams).also {
                it.height = bars.bottom
                navigationScrim.layoutParams = it
            }
            navigationScrim.visibility = if (bars.bottom > 0) View.VISIBLE else View.GONE
            windowInsets
        }
        setContentView(root)

        // Keep durable WebView storage enabled for the offline shell and IndexedDB.
        CookieManager.getInstance().setAcceptCookie(true)
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            loadsImagesAutomatically = true
            blockNetworkImage = false
            defaultTextEncodingName = "UTF-8"
        }

        browser.addJavascriptInterface(WebAppInterface(), "AndroidBridge")
        browser.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest
            ): android.webkit.WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

            override fun shouldInterceptRequest(
                view: WebView?, url: String
            ): android.webkit.WebResourceResponse? = assetLoader.shouldInterceptRequest(Uri.parse(url))

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                webPageReady = false
                trustedMainFrame = isTrustedAppUrl(url.orEmpty())
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
                if (isTrustedAppUrl(uri.toString()) || scheme in setOf("about", "blob", "data")) return false
                if (scheme == "ghostcaffee") {
                    handleDeepLink(uri)
                    return true
                }
                if (scheme in setOf("http", "https", "mailto", "tel")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                        showToast("لا يوجد تطبيق مناسب لفتح هذا الرابط.")
                    }
                    return true
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webPageReady = isTrustedAppUrl(url.orEmpty())
                dispatchPendingChat()
            }
        }

        browser.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?, callback: ValueCallback<Array<Uri>>,
                params: WebChromeClient.FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val chooserIntent = params.createIntent().apply {
                        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(chooserIntent, REQ_FILE_CHOOSER)
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    showToast("تعذّر فتح منتقي الملفات على هذا الجهاز.")
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { handleWebPermissionRequest(request) }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pendingWebPermissionRequest === request) pendingWebPermissionRequest = null
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String, callback: GeolocationPermissions.Callback
            ) {
                runOnUiThread { requestLocationForWeb(origin, callback) }
            }

            override fun onGeolocationPermissionsHidePrompt() {
                pendingGeoCallback = null
                pendingGeoOrigin = null
            }
        }

        browser.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.isNullOrBlank()) return@setDownloadListener
            when {
                url.startsWith("data:") -> {
                    val filename = guessFilename(contentDisposition, mimeType, "Ghost Caffee-download")
                    if (!saveDataUrlInternal(filename, mimeType, url)) showToast("تعذّر حفظ الملف.")
                }
                url.startsWith("https://") || url.startsWith("http://") -> try {
                    val request = DownloadManager.Request(Uri.parse(url)).apply {
                        setTitle(guessFilename(contentDisposition, mimeType, "Ghost Caffee-download"))
                        setDescription("تنزيل ملف من Ghost Caffee")
                        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        setAllowedOverMetered(true)
                        setAllowedOverRoaming(false)
                        if (mimeType != null) setMimeType(mimeType)
                        CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                        userAgent?.let { addRequestHeader("User-Agent", it) }
                        val downloadName = guessFilename(contentDisposition, mimeType, "Ghost Caffee-download")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "GhostCaffee/$downloadName")
                        } else {
                            setDestinationInExternalFilesDir(this@MainActivity, Environment.DIRECTORY_DOWNLOADS, downloadName)
                        }
                    }
                    (getSystemService(DOWNLOAD_SERVICE) as? DownloadManager)?.enqueue(request)
                } catch (_: Exception) {
                    showToast("تعذّر بدء التنزيل.")
                }
            }
        }

        browser.loadUrl(START_URL)
    }

    private fun configureServiceWorkerAssetAccess() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                object : ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): android.webkit.WebResourceResponse? =
                        assetLoader.shouldInterceptRequest(request.url)
                }
            )
        }
    }

    private fun configureSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).also { controller ->
            controller.setAppearanceLightStatusBars(false)
            controller.setAppearanceLightNavigationBars(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
    }

    private fun isTrustedAppUrl(value: String): Boolean = try {
        val uri = Uri.parse(value)
        uri.scheme.equals("https", true) && uri.host.equals(ASSET_HOST, true) &&
            uri.path?.startsWith("/assets/") == true
    } catch (_: Exception) { false }

    private fun isTrustedOrigin(value: String): Boolean = try {
        val uri = Uri.parse(value)
        uri.scheme.equals("https", true) && uri.host.equals(ASSET_HOST, true)
    } catch (_: Exception) { false }

    private fun handleWebPermissionRequest(request: PermissionRequest) {
        if (!isTrustedOrigin(request.origin.toString())) {
            request.deny(); return
        }
        val approvedResources = mutableListOf<String>()
        val neededPermissions = mutableListOf<String>()
        for (resource in request.resources) {
            when (resource) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                    approvedResources += resource
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        neededPermissions += Manifest.permission.RECORD_AUDIO
                }
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                    approvedResources += resource
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                        neededPermissions += Manifest.permission.CAMERA
                }
                else -> { request.deny(); return }
            }
        }
        if (approvedResources.isEmpty()) { request.deny(); return }
        if (neededPermissions.isEmpty()) {
            request.grant(approvedResources.toTypedArray()); return
        }
        pendingWebPermissionRequest?.deny()
        pendingWebPermissionRequest = request
        ActivityCompat.requestPermissions(this, neededPermissions.distinct().toTypedArray(), REQ_MEDIA)
    }

    private fun requestLocationForWeb(origin: String, callback: GeolocationPermissions.Callback) {
        if (!isTrustedOrigin(origin)) { callback.invoke(origin, false, false); return }
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) { callback.invoke(origin, true, false); return }
        pendingGeoOrigin = origin
        pendingGeoCallback = callback
        ActivityCompat.requestPermissions(this, arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
        ), REQ_LOCATION)
    }

    @Deprecated("Deprecated in Android API; retained for compatibility with permission callbacks")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_NOTIFICATIONS -> notificationPermissionPending = false
            REQ_MEDIA -> {
                val request = pendingWebPermissionRequest
                pendingWebPermissionRequest = null
                if (request != null) {
                    val audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    val cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    val approved = mutableListOf<String>()
                    for (resource in request.resources) {
                        when {
                            resource == PermissionRequest.RESOURCE_AUDIO_CAPTURE && audioGranted -> approved += resource
                            resource == PermissionRequest.RESOURCE_VIDEO_CAPTURE && cameraGranted -> approved += resource
                            else -> { request.deny(); return }
                        }
                    }
                    if (trustedMainFrame && approved.isNotEmpty()) request.grant(approved.toTypedArray()) else request.deny()
                }
            }
            REQ_LOCATION -> {
                val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val origin = pendingGeoOrigin
                val callback = pendingGeoCallback
                if (origin != null && callback != null) callback.invoke(origin, granted, false)
                pendingGeoCallback = null
                pendingGeoOrigin = null
            }
        }
    }

    private fun dispatchPendingChat() {
        val browser = webView ?: return
        if (!webPageReady || pendingChatId.isEmpty()) return
        val id = pendingChatId
        pendingChatId = ""
        browser.evaluateJavascript("location.hash='chat=${Uri.encode(id)}';", null)
    }

    private fun getChatId(sourceIntent: Intent?): String {
        sourceIntent ?: return ""
        sourceIntent.getStringExtra("chatId")?.takeIf { it.isNotEmpty() }?.let { return it }
        val data = sourceIntent.data ?: return ""
        if (data.scheme == "ghostcaffee") {
            data.getQueryParameter("chatId")?.let { return it }
            if (data.host == "chat" && data.pathSegments.isNotEmpty()) return data.lastPathSegment.orEmpty()
        }
        return ""
    }

    private fun handleDeepLink(uri: Uri) {
        val id = getChatId(Intent(Intent.ACTION_VIEW, uri))
        if (id.isNotEmpty()) { pendingChatId = id; dispatchPendingChat() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingChatId = getChatId(intent)
        dispatchPendingChat()
    }

    @Deprecated("Deprecated in Android API; retained for WebView file chooser compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            filePathCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            filePathCallback = null
        }
    }

    @Deprecated("Deprecated in Android API; app keeps a WebView-owned navigation stack")
    override fun onBackPressed() {
        val browser = webView
        if (browser != null) {
            try {
                browser.evaluateJavascript(
                    "(function(){try{return !!(window.ghostCaffeeHandleBack && window.ghostCaffeeHandleBack()===true);}catch(e){return false;}})();"
                ) { handled -> if (handled != "true") confirmExitWithSecondPress() }
                return
            } catch (_: RuntimeException) { /* Use the safe exit flow below. */ }
        }
        confirmExitWithSecondPress()
    }

    private fun confirmExitWithSecondPress() {
        val now = System.currentTimeMillis()
        if (now - lastBackPress < 2_000L) { super.onBackPressed(); return }
        lastBackPress = now
        showToast("اضغط مرة أخرى للخروج")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "رسائل Ghost Caffee", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "إشعارات الرسائل الجديدة"
                enableVibration(false)
                setShowBadge(true)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun guessFilename(contentDisposition: String?, mimeType: String?, fallback: String): String {
        var name = fallback
        if (contentDisposition != null) {
            val pieces = contentDisposition.split("filename=", limit = 2)
            if (pieces.size == 2) name = pieces[1].replace("\"", "").trim()
        }
        name = File(name).name.replace(Regex("[^a-zA-Z0-9._() -]"), "_")
        if (name.isEmpty()) name = fallback
        if (!name.contains('.') && mimeType != null) {
            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.let { name += ".$it" }
        }
        return if (name.length > 160) name.takeLast(160) else name
    }

    private fun saveDataUrlInternal(filename: String?, mimeType: String?, dataUrl: String?): Boolean {
        return try {
            if (dataUrl == null || !dataUrl.startsWith("data:")) return false
            val comma = dataUrl.indexOf(',')
            if (comma < 0 || comma > 512 || !dataUrl.substring(0, comma).lowercase(Locale.ROOT).contains(";base64")) return false
            val bytes = android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
            val mime = mimeType?.takeIf { it.isNotEmpty() }?.split(';', limit = 2)?.get(0) ?: "application/octet-stream"
            val safeName = guessFilename(null, mime, filename ?: "Ghost Caffee-download")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/GhostCaffee")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
                try {
                    contentResolver.openOutputStream(uri)?.use { output -> output.write(bytes); output.flush() }
                        ?: throw IllegalStateException("Could not open Downloads output")
                } catch (error: Exception) {
                    contentResolver.delete(uri, null, null)
                    throw error
                }
                val finish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                contentResolver.update(uri, finish, null, null)
            } else {
                var dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                if (!dir.exists() && !dir.mkdirs()) return false
                FileOutputStream(File(dir, safeName)).use { it.write(bytes); it.flush() }
            }
            runOnUiThread { showToast("تم حفظ الملف: $safeName") }
            true
        } catch (error: Exception) {
            android.util.Log.e("Ghost Caffee", "Saving download failed", error)
            false
        }
    }

    private fun showToast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        pendingWebPermissionRequest?.deny()
        pendingWebPermissionRequest = null
        webView?.let { browser ->
            browser.removeJavascriptInterface("AndroidBridge")
            browser.stopLoading()
            browser.loadUrl("about:blank")
            browser.destroy()
        }
        webView = null
        super.onDestroy()
    }

    inner class WebAppInterface {
        @JavascriptInterface
        fun showNotification(title: String?, body: String?, chatId: String?, notifType: String?) {
            if (!trustedMainFrame || !NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED) return

            val openIntent = Intent(this@MainActivity, MainActivity::class.java).apply {
                putExtra("chatId", chatId ?: "")
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val requestCode = Math.floorMod((chatId ?: "ghostcaffee").hashCode(), Int.MAX_VALUE)
            val pendingIntent = PendingIntent.getActivity(
                this@MainActivity, requestCode, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val safeTitle = title?.takeIf { it.trim().isNotEmpty() } ?: "Ghost Caffee"
            val safeBody = body ?: ""
            val notification = NotificationCompat.Builder(this@MainActivity, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(safeTitle)
                .setContentText(safeBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(safeBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setVibrate(null)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(this@MainActivity).notify(maxOf(1, requestCode), notification)
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            if (!trustedMainFrame) return
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) runOnUiThread {
                if (notificationPermissionPending) return@runOnUiThread
                notificationPermissionPending = true
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS
                )
            }
        }

        @JavascriptInterface
        fun getNotificationPermission(): String {
            if (notificationPermissionPending) return "prompt"
            if (!NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) return "denied"
            if (Build.VERSION.SDK_INT < 33) return "granted"
            return if (ContextCompat.checkSelfPermission(
                    this@MainActivity, Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            ) "granted" else "denied"
        }

        @JavascriptInterface
        fun saveDataUrl(filename: String?, mimeType: String?, dataUrl: String?): Boolean =
            trustedMainFrame && saveDataUrlInternal(filename, mimeType, dataUrl)

    }
}
