package ai.restorank.bridge

import ai.restorank.restorankai2pos.R
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.core.content.ContextCompat
import android.webkit.*
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var txtStatus: TextView
    private lateinit var btnSound: ImageButton
    
    private var currentTab = "home"
    private lateinit var printerManager: PrinterManager
    private var isSoundEnabled = true

    companion object {
        private const val BASE_URL = "https://restorank.ai"
        private const val TAG = "RestoRankPOS"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        printerManager = PrinterManager(this)
        isSoundEnabled = printerManager.isKitchenSoundEnabled()
        
        initViews()
        setupWebView()
        setupClickListeners()
        updateStatus()
        
        // Start the auto-print service
        startService(Intent(this, PrintService::class.java))

        // Setup bottom navigation
        setupBottomNavigation()
        
        // Load default page
        navigateTo("home")
    }

    private fun initViews() {
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        txtStatus = findViewById(R.id.txtStatus)
        btnSound = findViewById(R.id.btnSound)

        swipeRefresh.setColorSchemeResources(
            android.R.color.holo_green_light,
            android.R.color.holo_blue_bright,
            android.R.color.holo_orange_light
        )
        swipeRefresh.setOnRefreshListener { webView.reload() }
        
        updateSoundButton()
    }

    private fun setupClickListeners() {
        findViewById<ImageButton>(R.id.btnPrinterSettings).setOnClickListener {
            startActivity(Intent(this, BridgeSettingsActivity::class.java))
        }

        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener {
            webView.reload()
        }
        
        btnSound.setOnClickListener {
            toggleSound()
        }
    }
    
    private fun toggleSound() {
        isSoundEnabled = !isSoundEnabled
        printerManager.setKitchenSoundEnabled(isSoundEnabled)
        updateSoundButton()
        
        val message = if (isSoundEnabled) "Kitchen Sound ON" else "Kitchen Sound OFF"
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    
    private fun updateSoundButton() {
        if (isSoundEnabled) {
            btnSound.setImageResource(R.drawable.ic_sound_on)
            btnSound.setColorFilter(ContextCompat.getColor(this, R.color.accent_green))
        } else {
            btnSound.setImageResource(R.drawable.ic_sound_off)
            btnSound.setColorFilter(ContextCompat.getColor(this, R.color.text_muted))
        }
    }
    
    private fun setupBottomNavigation() {
        findViewById<LinearLayout>(R.id.navHome).setOnClickListener {
            navigateTo("home")
        }
        
        findViewById<LinearLayout>(R.id.navTables).setOnClickListener {
            navigateTo("tables")
        }
        
        findViewById<LinearLayout>(R.id.navKds).setOnClickListener {
            navigateTo("kitchen")
        }
        
        findViewById<LinearLayout>(R.id.navDrawer).setOnClickListener {
            openCashDrawer()
        }
        
        findViewById<LinearLayout>(R.id.navOrders).setOnClickListener {
            navigateTo("orders")
        }
    }
    
    private fun openCashDrawer() {
        val printerManager = PrinterManager(this)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        
        Toast.makeText(this, "Opening drawer...", Toast.LENGTH_SHORT).show()
        
        executor.execute {
            try {
                val drawerPrinter = printerManager.getDrawerPrinter()
                if (drawerPrinter != null) {
                    val socket = java.net.Socket()
                    socket.connect(java.net.InetSocketAddress(drawerPrinter.ip, drawerPrinter.port), 5000)
                    val drawerCommand = byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())
                    socket.getOutputStream().write(drawerCommand)
                    socket.close()
                    
                    runOnUiThread {
                        Toast.makeText(this, "Drawer opened!", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val enabledPrinters = printerManager.getPrinters().filter { it.isEnabled }
                    if (enabledPrinters.isEmpty()) {
                        runOnUiThread {
                            Toast.makeText(this, "No printers configured", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        enabledPrinters.forEach { printer ->
                            try {
                                val socket = java.net.Socket()
                                socket.connect(java.net.InetSocketAddress(printer.ip, printer.port), 3000)
                                val drawerCommand = byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())
                                socket.getOutputStream().write(drawerCommand)
                                socket.close()
                            } catch (e: Exception) { /* try next */ }
                        }
                        runOnUiThread {
                            Toast.makeText(this, "Drawer command sent!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Drawer failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    
    private fun navigateTo(tab: String) {
        if (currentTab == tab && webView.url?.contains(tab) == true) {
            return
        }
        
        currentTab = tab
        val url = when (tab) {
            "home" -> "$BASE_URL/#/dashboard/pos"
            "tables" -> "$BASE_URL/#/dashboard/tables"
            "kitchen" -> "$BASE_URL/#/kitchen"
            "orders" -> "$BASE_URL/#/dashboard/orders"
            else -> "$BASE_URL/#/dashboard/pos"
        }
        
        webView.loadUrl(url)
        updateTabSelection(tab)
    }
    
    private fun updateTabSelection(selectedTab: String) {
        val primaryColor = ContextCompat.getColor(this, R.color.primary)
        val grayColor = ContextCompat.getColor(this, R.color.gray_600)
        
        // Reset all tabs (except drawer which has fixed amber color)
        findViewById<ImageView>(R.id.iconHome).setColorFilter(grayColor)
        findViewById<TextView>(R.id.labelHome).setTextColor(grayColor)
        findViewById<ImageView>(R.id.iconTables).setColorFilter(grayColor)
        findViewById<TextView>(R.id.labelTables).setTextColor(grayColor)
        findViewById<ImageView>(R.id.iconKds).setColorFilter(grayColor)
        findViewById<TextView>(R.id.labelKds).setTextColor(grayColor)
        findViewById<ImageView>(R.id.iconOrders).setColorFilter(grayColor)
        findViewById<TextView>(R.id.labelOrders).setTextColor(grayColor)
        
        // Highlight selected tab
        when (selectedTab) {
            "home" -> {
                findViewById<ImageView>(R.id.iconHome).setColorFilter(primaryColor)
                findViewById<TextView>(R.id.labelHome).setTextColor(primaryColor)
            }
            "tables" -> {
                findViewById<ImageView>(R.id.iconTables).setColorFilter(primaryColor)
                findViewById<TextView>(R.id.labelTables).setTextColor(primaryColor)
            }
            "kitchen" -> {
                findViewById<ImageView>(R.id.iconKds).setColorFilter(primaryColor)
                findViewById<TextView>(R.id.labelKds).setTextColor(primaryColor)
            }
            "orders" -> {
                findViewById<ImageView>(R.id.iconOrders).setColorFilter(primaryColor)
                findViewById<TextView>(R.id.labelOrders).setTextColor(primaryColor)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
                swipeRefresh.isRefreshing = false
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    progressBar.visibility = View.GONE
                    swipeRefresh.isRefreshing = false
                    Toast.makeText(this@MainActivity, "Connection error. Pull to refresh.", Toast.LENGTH_LONG).show()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return if (url.startsWith("http://") || url.startsWith("https://")) {
                    if (url.contains("restorank") || url.contains("replit")) {
                        false
                    } else {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        true
                    }
                } else {
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                progressBar.progress = newProgress
            }
        }

        // Add JavaScript interface for on-demand printing
        webView.addJavascriptInterface(PrinterBridge(this), "AndroidPrinter")
    }

    inner class PrinterBridge(private val context: Context) {
        private val printerManager = PrinterManager(context)

        @android.webkit.JavascriptInterface
        fun isAvailable(): Boolean {
            return true
        }

        @android.webkit.JavascriptInterface
        fun openCashDrawer(): String {
            return try {
                val drawerPrinters = printerManager.getPrinters().filter { it.isEnabled }
                if (drawerPrinters.isEmpty()) return "No printers"
                
                drawerPrinters.forEach { printer ->
                    try {
                        val command = byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())
                        printToThermal(printer.ip, printer.port, command)
                    } catch (e: Exception) {
                        android.util.Log.e("PrinterBridge", "Failed to open drawer: ${e.message}")
                    }
                }
                "OK"
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
        }

        /**
         * DEPRECATED: Direct JS bill printing removed.
         * All bill rendering MUST go through PrintService.formatBillFromJob via server print queue.
         * This ensures SINGLE SOURCE OF TRUTH for bill formatting.
         */
        @android.webkit.JavascriptInterface
        fun printBill(orderId: String, orderJson: String): String {
            android.util.Log.w("PrinterBridge", "[DEPRECATED] printBill JS call - use server print queue instead")
            android.util.Log.w("PrinterBridge", "Bill printing should use /api/orders/:id/request-bill-print endpoint")
            // Return deprecation message - caller should use print job queue
            return "DEPRECATED: Use print job queue. Bills print automatically via PrintService."
        }

        @android.webkit.JavascriptInterface
        fun testPrint(printerIp: String, printerPort: Int): String {
            return try {
                val testData = buildTestReceipt()
                printToThermal(printerIp, printerPort, testData)
                "OK"
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
        }

        // formatBillReceipt REMOVED - all bill rendering now in PrintService.formatBillFromJob

        private fun buildTestReceipt(): ByteArray {
            val sb = StringBuilder()
            val ESC = 0x1B.toChar()
            val GS = 0x1D.toChar()

            sb.append("${ESC}@")
            sb.append("${ESC}a${1.toChar()}")
            sb.append("${ESC}E${1.toChar()}")
            sb.append("RESTORANK\n")
            sb.append("${ESC}E${0.toChar()}")
            sb.append("Test Print OK\n")
            sb.append(java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()))
            sb.append("\n\n\n")
            sb.append("${GS}V${66.toChar()}${3.toChar()}")

            return sb.toString().toByteArray(Charsets.UTF_8)
        }

        private fun printToThermal(ip: String, port: Int, data: ByteArray) {
            var retries = 3
            var lastException: Exception? = null

            while (retries > 0) {
                val socket = java.net.Socket()
                try {
                    socket.connect(java.net.InetSocketAddress(ip, port), 5000)
                    socket.soTimeout = 5000
                    val output = socket.getOutputStream()
                    output.write(data)
                    output.flush()
                    socket.close()
                    return
                } catch (e: Exception) {
                    lastException = e
                    retries--
                    try { socket.close() } catch (ignored: Exception) {}
                    if (retries > 0) Thread.sleep(500)
                }
            }

            throw lastException ?: Exception("Failed to print after retries")
        }
    }

    private fun updateStatus() {
        val printerManager = PrinterManager(this)
        val printers = printerManager.getPrinters()
        val serviceRunning = PrintService.isRunning
        
        txtStatus.visibility = View.VISIBLE
        if (printers.isEmpty()) {
            txtStatus.text = "No printers configured - tap gear icon to add"
            txtStatus.setBackgroundColor(0xFFFEE2E2.toInt())
        } else {
            val status = if (serviceRunning) "Auto-print: ON" else "Auto-print: OFF"
            txtStatus.text = "$status | ${printers.size} printer(s) configured"
            txtStatus.setBackgroundColor(0xFFD1FAE5.toInt())
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        updateStatus()
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
