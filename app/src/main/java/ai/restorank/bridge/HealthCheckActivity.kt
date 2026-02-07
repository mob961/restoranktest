package ai.restorank.bridge

import ai.restorank.restorankai2pos.R
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class HealthCheckActivity : AppCompatActivity() {
    
    private lateinit var printerManager: PrinterManager
    private lateinit var spooler: LocalPrintSpooler
    private val executor = Executors.newFixedThreadPool(4)
    private val handler = Handler(Looper.getMainLooper())
    
    private lateinit var networkStatusDot: View
    private lateinit var networkStatus: TextView
    private lateinit var networkDetails: TextView
    private lateinit var serverStatusDot: View
    private lateinit var serverStatus: TextView
    private lateinit var serverDetails: TextView
    private lateinit var spoolerStatusDot: View
    private lateinit var spoolerStatus: TextView
    private lateinit var spoolerDetails: TextView
    private lateinit var printersContainer: LinearLayout
    private lateinit var txtLastCheck: TextView
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_health_check)
        
        printerManager = PrinterManager(this)
        spooler = LocalPrintSpooler(this)
        
        initViews()
        setupClickListeners()
        runHealthCheck()
    }
    
    private fun initViews() {
        networkStatusDot = findViewById(R.id.networkStatusDot)
        networkStatus = findViewById(R.id.networkStatus)
        networkDetails = findViewById(R.id.networkDetails)
        serverStatusDot = findViewById(R.id.serverStatusDot)
        serverStatus = findViewById(R.id.serverStatus)
        serverDetails = findViewById(R.id.serverDetails)
        spoolerStatusDot = findViewById(R.id.spoolerStatusDot)
        spoolerStatus = findViewById(R.id.spoolerStatus)
        spoolerDetails = findViewById(R.id.spoolerDetails)
        printersContainer = findViewById(R.id.printersContainer)
        txtLastCheck = findViewById(R.id.txtLastCheck)
    }
    
    private fun setupClickListeners() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener { runHealthCheck() }
        findViewById<Button>(R.id.btnFlushSpooler).setOnClickListener { flushSpooler() }
    }
    
    private fun runHealthCheck() {
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        txtLastCheck.text = "Last checked: ${timeFormat.format(Date())}"
        
        checkNetworkStatus()
        checkServerStatus()
        checkPrinters()
        checkSpooler()
    }
    
    private fun checkNetworkStatus() {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        
        if (capabilities != null) {
            val isWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val isCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            
            setStatusOnline(networkStatusDot, networkStatus, "Online")
            networkDetails.text = when {
                isWifi -> "WiFi connected"
                isCellular -> "Mobile data connected"
                else -> "Network connected"
            }
            startBreathingAnimation(networkStatusDot)
        } else {
            setStatusOffline(networkStatusDot, networkStatus, "Offline")
            networkDetails.text = "No network connection"
        }
    }
    
    private fun checkServerStatus() {
        serverStatus.text = "Checking..."
        serverStatus.setTextColor(ContextCompat.getColor(this, R.color.status_yellow))
        
        executor.execute {
            val startTime = System.currentTimeMillis()
            try {
                val url = URL("${printerManager.getServerUrl()}/api/health")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.requestMethod = "GET"
                
                val responseCode = conn.responseCode
                val pingTime = System.currentTimeMillis() - startTime
                conn.disconnect()
                
                handler.post {
                    if (responseCode == 200) {
                        setStatusOnline(serverStatusDot, serverStatus, "Online")
                        serverDetails.text = "Ping: ${pingTime}ms"
                        startBreathingAnimation(serverStatusDot)
                    } else {
                        setStatusOffline(serverStatusDot, serverStatus, "Error ($responseCode)")
                        serverDetails.text = "Server returned error"
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    setStatusOffline(serverStatusDot, serverStatus, "Unreachable")
                    serverDetails.text = e.message ?: "Connection failed"
                }
            }
        }
    }
    
    private fun checkPrinters() {
        printersContainer.removeAllViews()
        
        val printers = printerManager.getPrinters()
        if (printers.isEmpty()) {
            val emptyText = TextView(this).apply {
                text = "No printers configured"
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                textSize = 14f
                setPadding(0, 16, 0, 16)
            }
            printersContainer.addView(emptyText)
            return
        }
        
        printers.forEach { printer ->
            addPrinterCard(printer)
        }
    }
    
    private fun addPrinterCard(printer: PrinterManager.Printer) {
        val card = layoutInflater.inflate(R.layout.item_printer_health, printersContainer, false)
        
        val statusDot = card.findViewById<View>(R.id.printerStatusDot)
        val printerName = card.findViewById<TextView>(R.id.printerName)
        val printerStatusText = card.findViewById<TextView>(R.id.printerStatus)
        val printerDetails = card.findViewById<TextView>(R.id.printerDetails)
        
        printerName.text = printer.name
        printerDetails.text = "${printer.ip}:${printer.port}"
        printerStatusText.text = "Checking..."
        printerStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_yellow))
        
        printersContainer.addView(card)
        
        executor.execute {
            val isReachable = checkPrinterConnection(printer.ip, printer.port)
            handler.post {
                if (isReachable) {
                    setStatusOnline(statusDot, printerStatusText, "Connected")
                    startBreathingAnimation(statusDot)
                } else {
                    setStatusOffline(statusDot, printerStatusText, "Offline")
                }
            }
        }
    }
    
    private fun checkPrinterConnection(ip: String, port: Int): Boolean {
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(ip, port), 3000)
            socket.close()
            true
        } catch (e: Exception) {
            false
        }
    }
    
    private fun checkSpooler() {
        val status = spooler.getStatus()
        
        if (status.isActive) {
            setStatusOnline(spoolerStatusDot, spoolerStatus, "Ready")
            startBreathingAnimation(spoolerStatusDot)
        } else {
            setStatusOffline(spoolerStatusDot, spoolerStatus, "Inactive")
        }
        
        spoolerDetails.text = "Queued jobs: ${status.pendingJobs} | Offline storage: ${status.offlineJobs} job(s)"
    }
    
    private fun flushSpooler() {
        val flushed = spooler.flushOfflineQueue()
        Toast.makeText(this, "Flushed ${flushed.size} jobs to print queue", Toast.LENGTH_SHORT).show()
        checkSpooler()
    }
    
    private fun setStatusOnline(dot: View, text: TextView, status: String) {
        dot.setBackgroundResource(R.drawable.status_indicator_online)
        text.text = status
        text.setTextColor(ContextCompat.getColor(this, R.color.status_green))
    }
    
    private fun setStatusOffline(dot: View, text: TextView, status: String) {
        dot.setBackgroundResource(R.drawable.status_indicator_offline)
        text.text = status
        text.setTextColor(ContextCompat.getColor(this, R.color.status_red))
    }
    
    private fun startBreathingAnimation(view: View) {
        val scaleX = ObjectAnimator.ofFloat(view, "scaleX", 0.95f, 1.1f, 0.95f)
        val scaleY = ObjectAnimator.ofFloat(view, "scaleY", 0.95f, 1.1f, 0.95f)
        
        scaleX.duration = 2000
        scaleY.duration = 2000
        scaleX.repeatCount = ValueAnimator.INFINITE
        scaleY.repeatCount = ValueAnimator.INFINITE
        scaleX.interpolator = AccelerateDecelerateInterpolator()
        scaleY.interpolator = AccelerateDecelerateInterpolator()
        
        scaleX.start()
        scaleY.start()
    }
    
    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
