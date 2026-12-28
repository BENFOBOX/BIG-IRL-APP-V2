package uk.co.bigirl.sender

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity

class StreamBoxActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private var currentPage = StreamBoxPage.RECORDINGS
    private var hostIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "StreamBox"

        val container = LinearLayout(this).apply {
  orientation = LinearLayout.VERTICAL
  setBackgroundColor(Color.BLACK)
        }

        webView = WebView(this).apply {
  setBackgroundColor(Color.BLACK)
  settings.javaScriptEnabled = true
  settings.domStorageEnabled = true
  settings.mediaPlaybackRequiresUserGesture = true
  settings.allowFileAccess = false
  settings.allowContentAccess = false
  settings.cacheMode = WebSettings.LOAD_NO_CACHE
  webViewClient = createStreamBoxClient()
        }
        val toolbar = createToolbar()

        toolbar.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(
  8,
  8,
  8,
  8 + insets.systemWindowInsetBottom,
            )
            insets
        }

        container.addView(
            webView,
            LinearLayout.LayoutParams(
  ViewGroup.LayoutParams.MATCH_PARENT,
  0,
  1f,
            ),
        )

        container.addView(
            toolbar,
            LinearLayout.LayoutParams(
  ViewGroup.LayoutParams.MATCH_PARENT,
  ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        setContentView(container)
        loadRecordings()
    }

    private fun createToolbar(): LinearLayout =
        LinearLayout(this).apply {
  orientation = LinearLayout.HORIZONTAL
  setPadding(8, 8, 8, 8)
  setBackgroundColor(Color.rgb(16, 29, 43))

  addView(toolbarButton("BACK TO APP") { finish() })
  addView(toolbarButton("REFRESH") { loadRecordings() })
  addView(toolbarButton("MONITOR") { loadMonitor() })
        }

    private fun toolbarButton(
        label: String,
        action: () -> Unit,
    ): Button = Button(this).apply {
        text = label
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(
  0,
  ViewGroup.LayoutParams.WRAP_CONTENT,
  1f,
        ).apply {
  marginEnd = 4
        }
    }

    private fun loadRecordings() {
        loadPage(StreamBoxPage.RECORDINGS)
    }

    private fun loadMonitor() {
        loadPage(StreamBoxPage.MONITOR)
    }

    private fun loadPage(page: StreamBoxPage) {
        currentPage = page
        hostIndex = 0
        webView.clearCache(true)
        webView.webViewClient = createStreamBoxClient()
        loadCurrentHost()
    }

    private fun loadCurrentHost() {
        val url = streamBoxUrl(currentPage, streamBoxHosts[hostIndex])
        webView.loadUrl("$url?refresh=${System.currentTimeMillis()}")
    }

    private fun createStreamBoxClient() =
        object : WebViewClient() {
  override fun shouldOverrideUrlLoading(
      view: WebView,
      request: WebResourceRequest,
  ): Boolean {
      val scheme = request.url.scheme
      if (scheme == "http" || scheme == "https") {
          if (request.url.host in streamBoxHosts) return false
          startActivity(Intent(Intent.ACTION_VIEW, request.url))
          return true
      }
      return false
  }

  override fun onReceivedHttpAuthRequest(
      view: WebView,
      handler: HttpAuthHandler,
      host: String,
      realm: String,
  ) {
      showLogin(handler)
  }

  override fun onReceivedError(
      view: WebView,
      request: WebResourceRequest,
      error: WebResourceError,
  ) {
      if (!request.isForMainFrame || request.url.host != streamBoxHosts[hostIndex]) return
      if (hostIndex + 1 < streamBoxHosts.size) {
          hostIndex++
          loadCurrentHost()
      } else {
          showOfflinePage()
      }
  }
        }

    private fun showLogin(handler: HttpAuthHandler) {
        val username = EditText(this).apply { hint = "Username" }
        val password = EditText(this).apply {
  hint = "Password"
  inputType = 0x00000081
        }

        val form = LinearLayout(this).apply {
  orientation = LinearLayout.VERTICAL
  val padding = (20 * resources.displayMetrics.density).toInt()
  setPadding(padding, padding / 2, padding, 0)
  addView(username)
  addView(password)
        }

        AlertDialog.Builder(this)
  .setTitle("StreamBox sign in")
  .setMessage("Use the same login details as the recordings website.")
  .setView(form)
  .setPositiveButton("SIGN IN") { _, _ ->
      handler.proceed(
          username.text.toString(),
          password.text.toString(),
      )
  }
  .setNegativeButton("CANCEL") { _, _ -> handler.cancel() }
  .setOnCancelListener { handler.cancel() }
  .show()
    }

    private fun showOfflinePage() {
        val html = """
  <html>
  <body style="background:#071019;color:white;font-family:sans-serif;padding:24px">
  <h2>StreamBox unavailable</h2>
  <p>Connect to the home Wi-Fi, or enable Tailscale access for BIG IRL, then retry.</p>
  <button style="padding:14px;margin:6px" onclick="location.href='retry:'">RETRY</button>
  <button style="padding:14px;margin:6px" onclick="location.href='tailscale:'">OPEN TAILSCALE</button>
  <button style="padding:14px;margin:6px" onclick="location.href='browser:'">OPEN IN BROWSER</button>
  </body>
  </html>
        """.trimIndent()

        webView.webViewClient = object : WebViewClient() {
  override fun shouldOverrideUrlLoading(
      view: WebView,
      request: WebResourceRequest,
  ): Boolean {
      when (request.url.scheme) {
          "retry" -> loadPage(currentPage)
          "tailscale" -> openTailscale()
          "browser" -> startActivity(
              Intent(
                  Intent.ACTION_VIEW,
                  Uri.parse(streamBoxUrl(currentPage, streamBoxHosts.first())),
              )
          )
      }
      return true
  }
        }

        webView.loadDataWithBaseURL(
  null,
  html,
  "text/html",
  "UTF-8",
  null,
        )
    }

    private fun openTailscale() {
        val launchIntent = packageManager.getLaunchIntentForPackage(
  "com.tailscale.ipn"
        )
        if (launchIntent != null) {
  startActivity(launchIntent)
  return
        }

        Toast.makeText(
  this,
  "Tailscale is not installed",
  Toast.LENGTH_LONG,
        ).show()

        startActivity(
  Intent(
      Intent.ACTION_VIEW,
      Uri.parse(TAILSCALE_STORE_URL),
  )
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
  webView.goBack()
        } else {
  finish()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
  webView.stopLoading()
  webView.clearHistory()
  webView.webViewClient = WebViewClient()
  webView.destroy()
        }
        super.onDestroy()
    }

    private companion object {
        const val TAILSCALE_STORE_URL =
  "https://play.google.com/store/apps/details?id=com.tailscale.ipn"
    }
}
