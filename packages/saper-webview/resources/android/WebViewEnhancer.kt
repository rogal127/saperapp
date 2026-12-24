package com.saper.plugins.webview

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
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
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import com.nativephp.mobile.utils.WebViewProvider
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "SaperWebview"

private val resultKeys = AtomicInteger()

/**
 * Registers a one-shot activity result, launches it and unregisters it once
 * the result arrives. Returns false when nothing can handle the launch.
 */
private fun <I, O> FragmentActivity.launchOnce(
    contract: ActivityResultContract<I, O>,
    input: I,
    onResult: (O) -> Unit,
): Boolean {
    lateinit var launcher: ActivityResultLauncher<I>

    launcher = activityResultRegistry.register("saper-webview-${resultKeys.incrementAndGet()}", contract) { result ->
        launcher.unregister()
        onResult(result)
    }

    return try {
        launcher.launch(input)
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "Nothing can handle ${contract.javaClass.simpleName}", e)
        launcher.unregister()
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed to launch ${contract.javaClass.simpleName}", e)
        launcher.unregister()
        false
    }
}

/**
 * Fills three gaps in the NativePHP WebView, whose WebChromeClient overrides
 * none of onGeolocationPermissionsShowPrompt, onPermissionRequest and
 * onShowFileChooser: without them the WebView refuses every
 * navigator.geolocation and getUserMedia request, and <input type="file">
 * opens nothing.
 *
 * The WebView is created lazily, so this watches the activity's layout and
 * wraps the client of whichever WebView the activity currently has.
 */
internal object WebViewEnhancer {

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

        if (current is EnhancedChromeClient) {
            return
        }

        webView.webChromeClient = EnhancedChromeClient(activity, current ?: WebChromeClient())
        Log.d(TAG, "WebView enhancements installed")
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

    fun requester(activity: FragmentActivity) = PermissionRequester(activity, permissions)

    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * Asks Android for a group of permissions, one system dialog at a time; any
 * one of them is enough. Callbacks that arrive while the dialog is open wait
 * for its answer. Main thread only.
 */
internal class PermissionRequester(
    private val activity: FragmentActivity,
    private val permissions: Array<String>,
) {
    private val waiting = mutableListOf<(Boolean) -> Unit>()
    private var isAsking = false

    fun request(onResult: (Boolean) -> Unit) {
        if (isGranted()) {
            onResult(true)
            return
        }

        waiting += onResult

        if (isAsking) {
            return
        }

        isAsking = true

        val launched = activity.launchOnce(ActivityResultContracts.RequestMultiplePermissions(), permissions) {
            isAsking = false
            answerWaiting()
        }

        if (!launched) {
            isAsking = false
            answerWaiting()
        }
    }

    private fun isGranted(): Boolean = permissions.any {
        ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun answerWaiting() {
        val granted = isGranted()
        val callbacks = waiting.toList()
        waiting.clear()
        callbacks.forEach { it(granted) }
    }
}

/**
 * Answers <input type="file">. For images a dialog offers the camera or the
 * Android photo picker (`capture` goes straight to the camera); anything
 * else opens the system document picker.
 */
internal class FileChooser(private val activity: FragmentActivity) {

    fun show(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams) {
        val answer = OneAnswer(callback)
        val mimeTypes = mimeTypesOf(params.acceptTypes)
        val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val imagesOnly = mimeTypes.isNotEmpty() && mimeTypes.all { it.startsWith("image/") }

        when {
            imagesOnly && params.isCaptureEnabled -> takePhoto(answer) { pickImages(answer, multiple) }
            imagesOnly -> askImageSource(answer, multiple)
            else -> pickDocuments(answer, mimeTypes, multiple)
        }
    }

    private fun askImageSource(answer: OneAnswer, multiple: Boolean) {
        AlertDialog.Builder(activity)
            .setTitle("Dodaj zdjęcie")
            .setItems(arrayOf("Zrób zdjęcie", "Wybierz z galerii")) { _, which ->
                if (which == 0) {
                    takePhoto(answer) { pickImages(answer, multiple) }
                } else {
                    pickImages(answer, multiple)
                }
            }
            .setOnCancelListener { answer.send(null) }
            .show()
    }

    private fun takePhoto(answer: OneAnswer, onUnavailable: () -> Unit) {
        val photo = newCameraFile()
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", photo)

        val launched = activity.launchOnce(ActivityResultContracts.TakePicture(), uri) { saved ->
            if (saved && photo.length() > 0) {
                answer.send(arrayOf(uri))
            } else {
                photo.delete()
                answer.send(null)
            }
        }

        if (!launched) {
            photo.delete()
            Toast.makeText(activity, "Nie można otworzyć aparatu", Toast.LENGTH_SHORT).show()
            onUnavailable()
        }
    }

    private fun pickImages(answer: OneAnswer, multiple: Boolean) {
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

        val launched = if (multiple) {
            activity.launchOnce(ActivityResultContracts.PickMultipleVisualMedia(), request) { uris ->
                answer.send(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
            }
        } else {
            activity.launchOnce(ActivityResultContracts.PickVisualMedia(), request) { uri ->
                answer.send(uri?.let { arrayOf(it) })
            }
        }

        if (!launched) {
            answer.send(null)
        }
    }

    private fun pickDocuments(answer: OneAnswer, mimeTypes: List<String>, multiple: Boolean) {
        val types = mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray()

        val launched = if (multiple) {
            activity.launchOnce(ActivityResultContracts.OpenMultipleDocuments(), types) { uris ->
                answer.send(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
            }
        } else {
            activity.launchOnce(ActivityResultContracts.OpenDocument(), types) { uri ->
                answer.send(uri?.let { arrayOf(it) })
            }
        }

        if (!launched) {
            answer.send(null)
        }
    }

    /**
     * Camera photos live in the cache, where NativePHP's FileProvider serves
     * them. The WebView reads a photo only when the form is sent, so earlier
     * ones are kept for a day rather than deleted on the next shot.
     */
    private fun newCameraFile(): File {
        val directory = File(activity.cacheDir, "saper-camera").apply { mkdirs() }
        val dayAgo = System.currentTimeMillis() - 24 * 60 * 60 * 1000

        directory.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.delete() }

        return File(directory, "zdjecie-${System.currentTimeMillis()}.jpg")
    }

    /** Turns the accept attribute (MIME types and .extensions) into MIME types. */
    private fun mimeTypesOf(acceptTypes: Array<String>?): List<String> =
        acceptTypes.orEmpty()
            .flatMap { it.split(',') }
            .map { it.trim().lowercase() }
            .mapNotNull { type ->
                when {
                    type.startsWith(".") -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(type.drop(1))
                    type.contains('/') -> type
                    else -> null
                }
            }
            .distinct()

    /** The WebView must hear back exactly once per chooser, even on cancel. */
    private class OneAnswer(private val callback: ValueCallback<Array<Uri>>) {
        private var isSent = false

        fun send(uris: Array<Uri>?) {
            if (isSent) {
                return
            }

            isSent = true
            callback.onReceiveValue(uris)
        }
    }
}

/**
 * Hands every call to the NativePHP client it wraps, except the geolocation
 * prompt, microphone requests and the file chooser, which it handles itself.
 */
internal class EnhancedChromeClient(
    activity: FragmentActivity,
    private val delegate: WebChromeClient,
) : WebChromeClient() {

    private val locationRequester = LocationPermission.requester(activity)

    private val microphoneRequester =
        PermissionRequester(activity, arrayOf(Manifest.permission.RECORD_AUDIO))

    private val fileChooser = FileChooser(activity)

    override fun onGeolocationPermissionsShowPrompt(
        origin: String,
        callback: GeolocationPermissions.Callback,
    ) {
        if (!isAppOrigin(Uri.parse(origin))) {
            Log.w(TAG, "Location refused for a page outside the app: $origin")
            callback.invoke(origin, false, false)
            return
        }

        locationRequester.request { granted -> callback.invoke(origin, granted, false) }
    }

    /** Only the app's own pages, served by the embedded PHP server, get the location or microphone. */
    private fun isAppOrigin(origin: Uri): Boolean = origin.host in setOf("127.0.0.1", "localhost")

    override fun onPermissionRequest(request: PermissionRequest) {
        val wantsOnlyMicrophone =
            request.resources.contentEquals(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))

        if (!wantsOnlyMicrophone || !isAppOrigin(request.origin)) {
            delegate.onPermissionRequest(request)
            return
        }

        microphoneRequester.request { granted ->
            if (granted) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            } else {
                request.deny()
            }
        }
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        fileChooser.show(filePathCallback, fileChooserParams)
        return true
    }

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

    override fun onPermissionRequestCanceled(request: PermissionRequest) =
        delegate.onPermissionRequestCanceled(request)

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean =
        delegate.onConsoleMessage(consoleMessage)

    override fun getDefaultVideoPoster(): Bitmap? = delegate.defaultVideoPoster

    override fun getVideoLoadingProgressView(): View? = delegate.videoLoadingProgressView

    override fun getVisitedHistory(callback: ValueCallback<Array<String>>) =
        delegate.getVisitedHistory(callback)
}
