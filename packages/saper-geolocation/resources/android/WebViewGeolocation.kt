package com.saper.plugins.geolocation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nativephp.mobile.utils.WebViewProvider

private const val TAG = "SaperGeolocation"

/**
 * Makes navigator.geolocation work in the NativePHP WebView.
 *
 * The WebView refuses every geolocation request unless its WebChromeClient
 * overrides onGeolocationPermissionsShowPrompt, and the NativePHP client does
 * not. The WebView is also created lazily, so this watches the activity's
 * layout and wraps the client of whichever WebView the activity currently has.
 */
internal object WebViewGeolocation {

    fun install(activity: FragmentActivity) {
        activity.runOnUiThread {
            activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
                wrapChromeClient(activity)
            }
            wrapChromeClient(activity)
        }
    }

    private fun wrapChromeClient(activity: FragmentActivity) {
        val webView = (activity as? WebViewProvider)?.getWebViewOrNull() ?: return
        val current = webView.webChromeClient

        if (current is GeolocationChromeClient) {
            return
        }

        webView.webChromeClient = GeolocationChromeClient(activity, current ?: WebChromeClient())
        Log.d(TAG, "Geolocation handler installed on the WebView")
    }
}

internal object LocationPermission {

    private val permissions = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    fun status(context: Context): String = when {
        isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION) -> "granted"
        isGranted(context, Manifest.permission.ACCESS_COARSE_LOCATION) -> "approximate"
        else -> "denied"
    }

    fun isGranted(context: Context): Boolean = permissions.any { isGranted(context, it) }

    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Asks Android for location access, one system dialog at a time.
     * Callbacks that arrive while the dialog is open wait for its answer.
     * Main thread only.
     */
    class Requester(private val activity: FragmentActivity) {
        private val waiting = mutableListOf<(Boolean) -> Unit>()
        private var launcher: ActivityResultLauncher<Array<String>>? = null

        fun request(onResult: (Boolean) -> Unit) {
            if (isGranted(activity)) {
                onResult(true)
                return
            }

            waiting += onResult

            if (launcher != null) {
                return
            }

            launcher = activity.activityResultRegistry.register(
                "saper-geolocation-${System.identityHashCode(this)}",
                ActivityResultContracts.RequestMultiplePermissions(),
            ) {
                launcher?.unregister()
                launcher = null

                val granted = isGranted(activity)
                val callbacks = waiting.toList()
                waiting.clear()
                callbacks.forEach { it(granted) }
            }

            launcher?.launch(permissions)
        }
    }
}

/**
 * Hands every call to the NativePHP client it wraps, except the geolocation
 * prompt, which it answers with the Android location permission.
 */
internal class GeolocationChromeClient(
    activity: FragmentActivity,
    private val delegate: WebChromeClient,
) : WebChromeClient() {

    private val requester = LocationPermission.Requester(activity)

    override fun onGeolocationPermissionsShowPrompt(
        origin: String,
        callback: GeolocationPermissions.Callback,
    ) {
        if (!isAppOrigin(origin)) {
            Log.w(TAG, "Location refused for a page outside the app: $origin")
            callback.invoke(origin, false, false)
            return
        }

        requester.request { granted -> callback.invoke(origin, granted, false) }
    }

    /** Only the app's own pages, served by the embedded PHP server, get the location. */
    private fun isAppOrigin(origin: String): Boolean =
        Uri.parse(origin).host in setOf("127.0.0.1", "localhost")

    override fun onGeolocationPermissionsHidePrompt() = delegate.onGeolocationPermissionsHidePrompt()

    override fun onProgressChanged(view: WebView, newProgress: Int) =
        delegate.onProgressChanged(view, newProgress)

    override fun onReceivedTitle(view: WebView, title: String?) = delegate.onReceivedTitle(view, title)

    override fun onReceivedIcon(view: WebView, icon: Bitmap?) = delegate.onReceivedIcon(view, icon)

    override fun onReceivedTouchIconUrl(view: WebView, url: String?, precomposed: Boolean) =
        delegate.onReceivedTouchIconUrl(view, url, precomposed)

    override fun onShowCustomView(view: View, callback: CustomViewCallback) =
        delegate.onShowCustomView(view, callback)

    override fun onHideCustomView() = delegate.onHideCustomView()

    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message,
    ): Boolean = delegate.onCreateWindow(view, isDialog, isUserGesture, resultMsg)

    override fun onRequestFocus(view: WebView) = delegate.onRequestFocus(view)

    override fun onCloseWindow(window: WebView) = delegate.onCloseWindow(window)

    override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean =
        delegate.onJsAlert(view, url, message, result)

    override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean =
        delegate.onJsConfirm(view, url, message, result)

    override fun onJsPrompt(
        view: WebView,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult,
    ): Boolean = delegate.onJsPrompt(view, url, message, defaultValue, result)

    override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean =
        delegate.onJsBeforeUnload(view, url, message, result)

    override fun onPermissionRequest(request: PermissionRequest) = delegate.onPermissionRequest(request)

    override fun onPermissionRequestCanceled(request: PermissionRequest) =
        delegate.onPermissionRequestCanceled(request)

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean =
        delegate.onConsoleMessage(consoleMessage)

    override fun getDefaultVideoPoster(): Bitmap? = delegate.defaultVideoPoster

    override fun getVideoLoadingProgressView(): View? = delegate.videoLoadingProgressView

    override fun getVisitedHistory(callback: ValueCallback<Array<String>>) =
        delegate.getVisitedHistory(callback)

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean = delegate.onShowFileChooser(webView, filePathCallback, fileChooserParams)
}
