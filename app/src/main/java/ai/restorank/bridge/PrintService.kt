package ai.restorank.bridge

import ai.restorank.restorankai2pos.R
import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PrintService : Service() {

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var printerManager: PrinterManager
    private lateinit var voiceManager: VoiceManager
    private var isPolling = false
    private val processedOrderIds = mutableSetOf<String>()
    private val processedBillIds = mutableSetOf<String>()
    private val processedDrawerIds = mutableSetOf<String>()
    private val processedTestPrintIds = mutableSetOf<String>()
    
    // WebSocket for instant notifications
    private var webSocket: WebSocket? = null
    private val okHttpClient = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    companion object {
        private const val TAG = "PrintService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "print_service_channel"
        
        var isRunning = false
            private set
    }

    override fun onCreate() {
        super.onCreate()
        printerManager = PrinterManager(this)
        voiceManager = VoiceManager(this)
        createNotificationChannel()
        isRunning = true
        Log.d(TAG, "PrintService created (KITCHEN mode with voice)")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, createNotification())
        
        if (!isPolling && printerManager.isAutoPrintEnabled()) {
            startPolling()
        }
        
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        isPolling = false
        isRunning = false
        disconnectWebSocket()
        voiceManager.shutdown()
        executor.shutdown()
        Log.d(TAG, "PrintService destroyed")
    }
    
    private fun disconnectWebSocket() {
        webSocket?.close(1000, "Service stopping")
        webSocket = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Auto Print Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background service for automatic order printing"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val voiceStatus = if (VoiceManager.voiceEnabled) "Voice ON" else "Voice OFF"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RestoRank Kitchen")
            .setContentText("KOT Print + $voiceStatus | Monitoring orders...")
            .setSmallIcon(R.drawable.ic_printer)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun startPolling() {
        isPolling = true
        
        // Sync printers from server on start
        executor.execute {
            printerManager.syncPrintersFromServer()
        }
        
        // Connect to WebSocket for instant notifications (primary mode)
        connectWebSocket()
        
        // Start minimal fallback polling (only when WebSocket disconnected)
        startFallbackPolling()
    }
    
    private var wsConnected = false
    
    private fun startFallbackPolling() {
        // Only poll if WebSocket is disconnected (fallback mode)
        if (!isPolling) return
        
        executor.execute {
            try {
                // Only fetch if WebSocket is not connected
                if (!wsConnected) {
                    syncCounter++
                    if (syncCounter >= 10) {
                        syncCounter = 0
                        printerManager.syncPrintersFromServer()
                    }
                    processPrintJobs()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Fallback poll error: ${e.message}")
            }
            
            // Schedule next check (longer interval when WS is connected)
            val interval = if (wsConnected) 30000L else printerManager.getPollInterval()
            handler.postDelayed({
                if (isPolling && printerManager.isAutoPrintEnabled()) {
                    startFallbackPolling()
                }
            }, interval)
        }
    }
    
    private fun connectWebSocket() {
        val baseUrl = printerManager.getServerUrl()
        val restaurantId = printerManager.getRestaurantId()
        
        if (baseUrl.isEmpty() || restaurantId.isEmpty()) {
            Log.e(TAG, "Cannot connect WebSocket: missing server URL or restaurant ID")
            return
        }
        
        // Security: Only allow secure WebSocket connections (wss://)
        if (!baseUrl.startsWith("https://")) {
            Log.e(TAG, "Cannot connect WebSocket: server URL must use HTTPS for secure connection")
            return
        }
        
        // Convert HTTPS URL to WSS URL
        val wsUrl = baseUrl.replace("https://", "wss://")
        val fullUrl = "$wsUrl/ws?restaurantId=$restaurantId"
        
        Log.d(TAG, "Connecting WebSocket to: $fullUrl")
        
        val request = Request.Builder()
            .url(fullUrl)
            .build()
        
        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket connected - switching to instant mode")
                wsConnected = true
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "WebSocket message: $text")
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type", "")
                    
                    // When new print job notification arrives, immediately fetch and process
                    if (type == "print_job:new") {
                        Log.d(TAG, "New print job notification - fetching immediately")
                        // Vibrate for new order notification
                        printerManager.vibrate()
                        executor.execute {
                            processPrintJobs()
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to parse WebSocket message: ${e.message}")
                }
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failed: ${t.message}")
                wsConnected = false
                // Attempt to reconnect after 3 seconds (faster reconnect)
                handler.postDelayed({
                    if (isPolling) {
                        connectWebSocket()
                    }
                }, 3000)
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code $reason")
                wsConnected = false
                // Attempt to reconnect after 3 seconds if still running
                handler.postDelayed({
                    if (isPolling) {
                        connectWebSocket()
                    }
                }, 3000)
            }
        })
    }
    
    private fun processPrintJobs() {
        try {
            val printJobs = fetchPrintJobs()
            printJobs.forEach { job ->
                val jobId = job.optString("id")
                val jobType = job.optString("type", "kot")
                
                if (jobId.isNotEmpty()) {
                    if ((jobType == "bill" || jobType == "receipt") && !processedBillIds.contains(jobId)) {
                        processedBillIds.add(jobId)
                        printBillFromJob(job)
                        
                        if (processedBillIds.size > 100) {
                            processedBillIds.remove(processedBillIds.first())
                        }
                    } else if (jobType == "kot" && !processedOrderIds.contains(jobId)) {
                        processedOrderIds.add(jobId)
                        printKotFromJob(job)
                        printerManager.setLastOrderId(job.optString("orderId"))
                        
                        if (processedOrderIds.size > 100) {
                            processedOrderIds.remove(processedOrderIds.first())
                        }
                    } else if (jobType == "drawer" && !processedDrawerIds.contains(jobId)) {
                        processedDrawerIds.add(jobId)
                        openDrawerFromJob(job)
                        
                        if (processedDrawerIds.size > 50) {
                            processedDrawerIds.remove(processedDrawerIds.first())
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing print jobs: ${e.message}")
        }
    }

    private var syncCounter = 0

    private fun fetchPrintJobs(): List<JSONObject> {
        val baseUrl = printerManager.getServerUrl()
        val restaurantId = printerManager.getRestaurantId()
        
        return try {
            val url = URL("$baseUrl/api/restaurants/$restaurantId/print-jobs")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Cache-Control", "no-cache")

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()
                conn.disconnect()
                
                val array = JSONArray(response)
                (0 until array.length()).map { array.getJSONObject(it) }
            } else {
                conn.disconnect()
                emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch print jobs: ${e.message}")
            emptyList()
        }
    }

    private fun acknowledgePrintJob(jobId: String) {
        val baseUrl = printerManager.getServerUrl()
        
        try {
            val url = URL("$baseUrl/api/print-jobs/$jobId/acknowledge")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            
            val output = OutputStreamWriter(conn.outputStream)
            output.write("{}")
            output.flush()
            output.close()
            
            val responseCode = conn.responseCode
            conn.disconnect()
            
            if (responseCode == 200) {
                Log.d(TAG, "Print job $jobId acknowledged")
            } else {
                Log.e(TAG, "Failed to acknowledge print job: $responseCode")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to acknowledge print job: ${e.message}")
        }
    }

    private fun failPrintJob(jobId: String, errorMessage: String) {
        val baseUrl = printerManager.getServerUrl()
        
        try {
            val url = URL("$baseUrl/api/print-jobs/$jobId/fail")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            
            val output = OutputStreamWriter(conn.outputStream)
            output.write("{\"error\": \"$errorMessage\"}")
            output.flush()
            output.close()
            
            val responseCode = conn.responseCode
            conn.disconnect()
            
            if (responseCode == 200) {
                Log.d(TAG, "Print job $jobId marked as failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mark print job as failed: ${e.message}")
        }
    }

    private fun printKotFromJob(job: JSONObject) {
        val jobId = job.optString("id")
        val printerIp = job.optString("printerIp", "")
        val printerPortStr = job.optString("printerPort", "9100")
        val printerPort = printerPortStr.toIntOrNull() ?: 9100
        
        if (printerIp.isEmpty()) {
            Log.e(TAG, "KOT print job $jobId has no printer IP")
            failPrintJob(jobId, "No printer IP configured")
            return
        }
        
        Log.d(TAG, "Printing KOT job $jobId to $printerIp:$printerPort")
        
        // Voice announcement
        handler.post {
            voiceManager.speakKotOrder(job, repeatOnce = true)
        }
        
        try {
            val receipt = formatKotFromJob(job)
            printToThermal(printerIp, printerPort, receipt)
            Log.d(TAG, "KOT printed for job $jobId")
            acknowledgePrintJob(jobId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to print KOT: ${e.message}")
            failPrintJob(jobId, e.message ?: "Print failed")
        }
    }

    private fun printBillFromJob(job: JSONObject) {
        val jobId = job.optString("id")
        val printerIp = job.optString("printerIp", "")
        val printerPortStr = job.optString("printerPort", "9100")
        val printerPort = printerPortStr.toIntOrNull() ?: 9100
        
        if (printerIp.isEmpty()) {
            Log.e(TAG, "Bill print job $jobId has no printer IP")
            failPrintJob(jobId, "No printer IP configured")
            return
        }
        
        Log.d(TAG, "Printing Bill job $jobId to $printerIp:$printerPort")
        
        try {
            val receipt = formatBillFromJob(job)
            printToThermal(printerIp, printerPort, receipt)
            Log.d(TAG, "Bill printed for job $jobId")
            acknowledgePrintJob(jobId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to print bill: ${e.message}")
            failPrintJob(jobId, e.message ?: "Print failed")
        }
    }

    private fun openDrawerFromJob(job: JSONObject) {
        val jobId = job.optString("id")
        val printerIp = job.optString("printerIp", "")
        val printerPortStr = job.optString("printerPort", "9100")
        val printerPort = printerPortStr.toIntOrNull() ?: 9100
        
        if (printerIp.isEmpty()) {
            Log.e(TAG, "Drawer job $jobId has no printer IP")
            failPrintJob(jobId, "No printer IP configured")
            return
        }
        
        Log.d(TAG, "Opening drawer for job $jobId on $printerIp:$printerPort")
        
        try {
            // ESC/POS command to open cash drawer (pulse pin 2)
            val drawerCommand = byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())
            
            val socket = Socket()
            socket.connect(java.net.InetSocketAddress(printerIp, printerPort), 5000)
            socket.getOutputStream().write(drawerCommand)
            socket.close()
            
            Log.d(TAG, "Drawer opened for job $jobId")
            acknowledgePrintJob(jobId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open drawer: ${e.message}")
            failPrintJob(jobId, e.message ?: "Drawer failed")
        }
    }

    private fun formatKotFromJob(job: JSONObject): ByteArray {
        val orderId = job.optString("orderId", "N/A").takeLast(6)
        val orderType = job.optString("orderType", "Dine-in")
        val tableName = job.optString("tableName", "")
        val isAddOn = job.optBoolean("isAddOn", false)
        val isNoteUpdate = job.optBoolean("isNoteUpdate", false)
        val isVoid = job.optBoolean("isVoid", false)
        val items = job.optJSONArray("items") ?: JSONArray()
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val sb = StringBuilder()
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        
        sb.append("${ESC}@")
        sb.append("${ESC}a${1.toChar()}")
        sb.append("${ESC}E${1.toChar()}")
        sb.append("${GS}!${0x10.toChar()}")
        
        // Show VOID header for voided items/orders
        if (isVoid) {
            sb.append("*** VOID ***\n")
            sb.append("${GS}!${0.toChar()}")
            sb.append("${ESC}E${0.toChar()}")
            sb.append("${ESC}a${1.toChar()}")
            sb.append("CANCELLED ITEMS\n")
            sb.append("${ESC}E${1.toChar()}")
            sb.append("${GS}!${0x10.toChar()}")
        }
        // Show UPDATE header for note changes
        else if (isNoteUpdate) {
            sb.append("*** UPDATE ***\n")
            sb.append("${GS}!${0.toChar()}")
            sb.append("${ESC}E${0.toChar()}")
            sb.append("${ESC}a${1.toChar()}")
            sb.append("NOTE CHANGED\n")
            sb.append("${ESC}E${1.toChar()}")
            sb.append("${GS}!${0x10.toChar()}")
        }
        // Show ADD-ON header for tickets with additional items
        else if (isAddOn) {
            sb.append("*** ADD-ON ***\n")
            sb.append("${GS}!${0.toChar()}")
            sb.append("${ESC}E${0.toChar()}")
            sb.append("${ESC}a${1.toChar()}")
            sb.append("NEW ITEMS ONLY\n")
            sb.append("${ESC}E${1.toChar()}")
            sb.append("${GS}!${0x10.toChar()}")
        }
        
        sb.append("KITCHEN ORDER\n")
        sb.append("${GS}!${0.toChar()}")
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("================================\n")
        sb.append("${ESC}a${0.toChar()}")
        
        sb.append("Order: #$orderId\n")
        sb.append("Type: $orderType\n")
        if (tableName.isNotEmpty()) {
            sb.append("Table: $tableName\n")
        }
        sb.append("Time: $time\n")
        
        sb.append("--------------------------------\n")
        
        sb.append("${ESC}E${1.toChar()}")
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val name = item.optString("name", "Item")
            val qty = item.optInt("quantity", 1)
            val variantName = item.optString("variantName", "")
            
            // Print item name with variant
            if (variantName.isNotEmpty()) {
                sb.append("${qty}x $name ($variantName)\n")
            } else {
                sb.append("${qty}x $name\n")
            }
            
            // Print selected options/add-ons
            val selectedOptions = item.optJSONArray("selectedOptions")
            if (selectedOptions != null && selectedOptions.length() > 0) {
                sb.append("${ESC}E${0.toChar()}")
                for (j in 0 until selectedOptions.length()) {
                    val opt = selectedOptions.getJSONObject(j)
                    val optName = opt.optString("name", "")
                    if (optName.isNotEmpty()) {
                        sb.append("   + $optName\n")
                    }
                }
                sb.append("${ESC}E${1.toChar()}")
            }
            
            // Print special instructions/notes with clear NOTE: label
            val instructions = item.optString("instructions", "")
            val notes = item.optString("notes", "")
            val itemNote = if (instructions.isNotEmpty()) instructions else notes
            if (itemNote.isNotEmpty()) {
                sb.append("${ESC}E${0.toChar()}")
                sb.append("   NOTE: $itemNote\n")
                sb.append("${ESC}E${1.toChar()}")
            }
            
            // Print void reason if present
            if (isVoid) {
                val reason = item.optString("reason", "")
                if (reason.isNotEmpty()) {
                    sb.append("${ESC}E${0.toChar()}")
                    sb.append("   REASON: $reason\n")
                    sb.append("${ESC}E${1.toChar()}")
                }
            }
        }
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("--------------------------------\n")
        sb.append("\n\n\n")
        sb.append("${GS}V${66.toChar()}${3.toChar()}")
        
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun formatBillFromJob(job: JSONObject): ByteArray {
        val jobId = job.optString("id", "UNKNOWN")
        val orderId = job.optString("orderId", "N/A").takeLast(8).uppercase()
        val orderType = job.optString("orderType", "Dine-in")
        val tableName = job.optString("tableName", "")
        val customerName = job.optString("customerName", "")
        val restaurantName = job.optString("restaurantName", "Restaurant")
        val restaurantId = job.optString("restaurantId", "UNKNOWN")
        val items = job.optJSONArray("items") ?: JSONArray()
        val total = job.optString("total", "0").toDoubleOrNull() ?: job.optDouble("total", 0.0)
        val paymentMethod = job.optString("paymentMethod", "")
        val time = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        
        // Check if this is a receipt (post-payment) or bill (pre-payment)
        val jobType = job.optString("type", "bill")
        val isReceipt = jobType == "receipt"
        
        // Get format settings from job (sent by server)
        val fmt = job.optJSONObject("formatSettings")
        
        // ═══════════════════════════════════════════════════════════════
        // LOGGING POINT 1: FUNCTION START
        // ═══════════════════════════════════════════════════════════════
        val docType = "bill" // Explicitly bill renderer, NOT kot
        val showOrderNumber = fmt?.optBoolean("showOrderNumber", true) ?: true
        val marker = fmt?.optString("footerText3", "NO_MARKER") ?: "NO_MARKER"
        
        Log.d(TAG, "═══════════════════════════════════════════════════════════════")
        Log.d(TAG, "[PRINT-RENDER] POINT 1: FUNCTION START")
        Log.d(TAG, "[PRINT-RENDER] jobId=$jobId restaurantId=$restaurantId")
        Log.d(TAG, "[PRINT-RENDER] docType=$docType")
        Log.d(TAG, "[PRINT-RENDER] formatSettings.showOrderNumber=$showOrderNumber")
        Log.d(TAG, "[PRINT-RENDER] marker=$marker")
        Log.d(TAG, "[PRINT-RENDER] formatSettings present=${fmt != null}")
        if (fmt == null) {
            Log.e(TAG, "[PRINT-RENDER] ❌ CRITICAL: formatSettings is NULL - using defaults!")
        }
        Log.d(TAG, "═══════════════════════════════════════════════════════════════")

        val sb = StringBuilder()
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        
        sb.append("${ESC}@")
        sb.append("${ESC}a${1.toChar()}")
        sb.append("${ESC}E${1.toChar()}")
        sb.append("${GS}!${0x11.toChar()}")
        
        // Header - use custom header text or restaurant name
        // Ignore legacy defaults like "RESTORANK" and use actual restaurant name
        val rawHeader = fmt?.optString("headerText", "")?.trim() ?: ""
        val headerText = if (rawHeader.isEmpty() || rawHeader.equals("RESTORANK", ignoreCase = true)) restaurantName else rawHeader
        sb.append("$headerText\n")
        sb.append("${GS}!${0.toChar()}")
        sb.append("${ESC}E${0.toChar()}")
        
        // Address (if enabled)
        val showAddress = fmt?.optBoolean("showAddress", true) ?: true
        val addressText = fmt?.optString("addressText", "")
        if (showAddress && !addressText.isNullOrEmpty()) {
            sb.append("$addressText\n")
        }
        
        // Phone (if enabled)
        val showPhone = fmt?.optBoolean("showPhone", true) ?: true
        val phoneText = fmt?.optString("phoneText", "")
        if (showPhone && !phoneText.isNullOrEmpty()) {
            sb.append("Tel: $phoneText\n")
        }
        
        // GST Number (if enabled)
        val showGstNumber = fmt?.optBoolean("showGstNumber", false) ?: false
        val gstNumberText = fmt?.optString("gstNumberText", "")
        if (showGstNumber && !gstNumberText.isNullOrEmpty()) {
            sb.append("GST: $gstNumberText\n")
        }
        
        sb.append("================================\n")
        // Show different header based on bill vs receipt
        if (isReceipt) {
            sb.append("      RECEIPT - PAID\n")
        } else {
            sb.append("          BILL\n")
        }
        sb.append("================================\n")
        
        sb.append("${ESC}a${0.toChar()}")
        
        // ═══════════════════════════════════════════════════════════════
        // LOGGING POINT 2: ORDER NUMBER LINE CONDITIONAL
        // ═══════════════════════════════════════════════════════════════
        Log.d(TAG, "[PRINT-RENDER] POINT 2: ORDER_NUMBER_LINE_WILL_RENDER=$showOrderNumber")
        
        // Order info based on settings (showOrderNumber already read at function start)
        if (showOrderNumber) {
            sb.append("Order: #$orderId\n")
        }
        
        val showDate = fmt?.optBoolean("showDate", true) ?: true
        if (showDate) {
            sb.append("Date: $time\n")
        }
        
        val showOrderType = fmt?.optBoolean("showOrderType", true) ?: true
        if (showOrderType) {
            sb.append("Type: $orderType\n")
        }
        
        val showTableNumber = fmt?.optBoolean("showTableNumber", true) ?: true
        if (showTableNumber && tableName.isNotEmpty()) {
            sb.append("Table: $tableName\n")
        }
        
        val showCustomerName = fmt?.optBoolean("showCustomerName", true) ?: true
        if (showCustomerName && customerName.isNotEmpty()) {
            sb.append("Customer: $customerName\n")
        }
        
        val showPaymentMethod = fmt?.optBoolean("showPaymentMethod", true) ?: true
        if (showPaymentMethod && paymentMethod.isNotEmpty()) {
            sb.append("Payment: ${paymentMethod.replaceFirstChar { it.uppercase() }}\n")
        }
        
        sb.append("--------------------------------\n")
        
        // Items
        var subtotal = 0.0
        val showItemQuantity = fmt?.optBoolean("showItemQuantity", true) ?: true
        val showItemPrice = fmt?.optBoolean("showItemPrice", true) ?: true
        val showItemOptions = fmt?.optBoolean("showItemOptions", true) ?: true
        val showItemNotes = fmt?.optBoolean("showItemNotes", true) ?: true
        
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val name = item.optString("name", "Item")
            val qty = item.optInt("quantity", 1)
            val price = item.optString("price", "0").toDoubleOrNull() ?: item.optDouble("price", 0.0)
            val lineTotal = price * qty
            subtotal += lineTotal
            
            val leftPart = if (showItemQuantity) "${qty}x $name" else name
            val rightPart = if (showItemPrice) "RM %.2f".format(lineTotal) else ""
            val spaces = 32 - leftPart.length - rightPart.length
            val padding = if (spaces > 0) " ".repeat(spaces) else " "
            sb.append("$leftPart$padding$rightPart\n")
            
            // Show options/addons
            if (showItemOptions) {
                val options = item.optJSONArray("selectedOptions")
                if (options != null) {
                    for (j in 0 until options.length()) {
                        val opt = options.optJSONObject(j)
                        val optName = opt?.optString("optionName", "") ?: ""
                        if (optName.isNotEmpty()) {
                            sb.append("  + $optName\n")
                        }
                    }
                }
            }
            
            // Show notes
            if (showItemNotes) {
                val notes = item.optString("instructions", "")
                if (notes.isNotEmpty()) {
                    sb.append("  * $notes\n")
                }
            }
        }
        
        sb.append("--------------------------------\n")
        
        // ═══════════════════════════════════════════════════════════════
        // PRE-CALCULATED AMOUNTS FROM SERVER (NO recalculation here)
        // The server sends calculatedAmounts with exact values from the POS UI.
        // This renderer ONLY prints those values. Never recompute tax/service/discount.
        // ═══════════════════════════════════════════════════════════════
        val calc = job.optJSONObject("calculatedAmounts")
        val calcSubtotal = calc?.optString("itemSubtotal", "0")?.toDoubleOrNull() ?: subtotal
        val calcDiscount = calc?.optString("discountAmount", "0")?.toDoubleOrNull() ?: 0.0
        val calcService = calc?.optString("serviceChargeAmount", "0")?.toDoubleOrNull() ?: 0.0
        val calcTax = calc?.optString("taxAmount", "0")?.toDoubleOrNull() ?: 0.0
        val calcGrandTotal = calc?.optString("grandTotal", "0")?.toDoubleOrNull() ?: total
        
        if (calc == null) {
            Log.w(TAG, "[BILL-CALC] calculatedAmounts missing (legacy job) - tax/service/discount lines will be suppressed, using job.total for grand total")
        }
        Log.d(TAG, "[BILL-CALC] Using pre-calculated amounts: subtotal=$calcSubtotal discount=$calcDiscount service=$calcService tax=$calcTax grandTotal=$calcGrandTotal")
        
        // TEMPORARY LOG: What Android received for discount and charges (remove after debugging)
        Log.w(TAG, "[BILL-DEBUG] ═══════════════════════════════════")
        Log.w(TAG, "[BILL-DEBUG] calculatedAmounts raw: ${calc?.toString() ?: "NULL"}")
        Log.w(TAG, "[BILL-DEBUG] discountAmount from calc: $calcDiscount")
        val debugCharges = job.optJSONArray("charges")
        Log.w(TAG, "[BILL-DEBUG] charges array: ${debugCharges?.toString() ?: "NULL"}")
        Log.w(TAG, "[BILL-DEBUG] charges length: ${debugCharges?.length() ?: 0}")
        if (debugCharges != null && debugCharges.length() > 0) {
            for (di in 0 until debugCharges.length()) {
                val dc = debugCharges.getJSONObject(di)
                Log.w(TAG, "[BILL-DEBUG] charge[$di]: name=${dc.optString("name","?")} label=${dc.optString("label","?")} amount=${dc.optString("amount","?")}")
            }
        }
        Log.w(TAG, "[BILL-DEBUG] ═══════════════════════════════════")
        
        // Subtotal
        val showSubtotal = fmt?.optBoolean("showSubtotal", true) ?: true
        if (showSubtotal) {
            val subtotalLine = "Subtotal"
            val subtotalValue = "RM %.2f".format(calcSubtotal)
            val subtotalSpaces = 32 - subtotalLine.length - subtotalValue.length
            sb.append("$subtotalLine${" ".repeat(maxOf(1, subtotalSpaces))}$subtotalValue\n")
        }
        
        // Discount (show as negative, only if discount > 0)
        if (calcDiscount > 0) {
            val discountLine = "Discount"
            val discountValue = "-RM %.2f".format(calcDiscount)
            val discountSpaces = 32 - discountLine.length - discountValue.length
            sb.append("$discountLine${" ".repeat(maxOf(1, discountSpaces))}$discountValue\n")
        }
        
        // Service charge (pre-calculated, only if > 0)
        val showServiceCharge = fmt?.optBoolean("showServiceCharge", false) ?: false
        val serviceChargePercentage = fmt?.optString("serviceChargePercentage", "0")?.toDoubleOrNull() ?: 0.0
        if (showServiceCharge && calcService > 0) {
            val scLabel = fmt?.optString("serviceChargeLabel", "Service Charge") ?: "Service Charge"
            val scLine = if (serviceChargePercentage > 0) "$scLabel (${serviceChargePercentage.toInt()}%)" else scLabel
            val scValue = "RM %.2f".format(calcService)
            val scSpaces = 32 - scLine.length - scValue.length
            sb.append("$scLine${" ".repeat(maxOf(1, scSpaces))}$scValue\n")
        }
        
        // Tax (pre-calculated, only if > 0)
        val showTax = fmt?.optBoolean("showTax", true) ?: true
        val taxPercentage = fmt?.optString("taxPercentage", "0")?.toDoubleOrNull() ?: 0.0
        if (showTax && calcTax > 0) {
            val taxLabel = fmt?.optString("taxLabel", "Tax") ?: "Tax"
            val taxLine = if (taxPercentage > 0) "$taxLabel (${taxPercentage.toInt()}%)" else taxLabel
            val taxValue = "RM %.2f".format(calcTax)
            val taxSpaces = 32 - taxLine.length - taxValue.length
            sb.append("$taxLine${" ".repeat(maxOf(1, taxSpaces))}$taxValue\n")
        }
        
        // Order Charges (corkage fees, delivery fees, etc.) - uses "name" key from server
        val charges = job.optJSONArray("charges")
        if (charges != null && charges.length() > 0) {
            for (i in 0 until charges.length()) {
                val charge = charges.getJSONObject(i)
                val chargeName = charge.optString("name", charge.optString("label", "Charge"))
                val chargeAmount = charge.optString("amount", "0").toDoubleOrNull() ?: charge.optDouble("amount", 0.0)
                val chargeTaxable = charge.optBoolean("isTaxable", true)
                
                val chargeLine = if (chargeTaxable) "$chargeName *" else chargeName
                val chargeValue = "RM %.2f".format(chargeAmount)
                val chargeSpaces = 32 - chargeLine.length - chargeValue.length
                sb.append("$chargeLine${" ".repeat(maxOf(1, chargeSpaces))}$chargeValue\n")
            }
        }
        
        // Grand Total (pre-calculated, exact match to POS UI)
        val showGrandTotal = fmt?.optBoolean("showGrandTotal", true) ?: true
        if (showGrandTotal) {
            sb.append("${ESC}E${1.toChar()}")
            sb.append("${GS}!${0x10.toChar()}")
            val totalLine = "TOTAL"
            val totalValue = "RM %.2f".format(calcGrandTotal)
            val totalSpaces = 32 - totalLine.length - totalValue.length
            sb.append("$totalLine${" ".repeat(maxOf(1, totalSpaces))}$totalValue\n")
            sb.append("${GS}!${0.toChar()}")
            sb.append("${ESC}E${0.toChar()}")
        }
        
        sb.append("================================\n")
        
        // QR Code (if enabled)
        val showQrCode = fmt?.optBoolean("showQrCode", false) ?: false
        val qrCodeUrl = fmt?.optString("qrCodeUrl", "")
        val qrCodeLabel = fmt?.optString("qrCodeLabel", "")
        if (showQrCode && !qrCodeUrl.isNullOrEmpty()) {
            sb.append("${ESC}a${1.toChar()}") // Center align
            if (!qrCodeLabel.isNullOrEmpty()) {
                sb.append("\n$qrCodeLabel\n")
            }
            // ESC/POS QR Code commands
            // GS ( k - QR Code function
            val qrData = qrCodeUrl.toByteArray(Charsets.UTF_8)
            val pL = (qrData.size + 3) % 256
            val pH = (qrData.size + 3) / 256
            
            // Set QR code model (Model 2)
            sb.append("${GS}(k${4.toChar()}${0.toChar()}${49.toChar()}${65.toChar()}${50.toChar()}${0.toChar()}")
            // Set QR code size (module size 4)
            sb.append("${GS}(k${3.toChar()}${0.toChar()}${49.toChar()}${67.toChar()}${4.toChar()}")
            // Set error correction level (L = 48, M = 49, Q = 50, H = 51)
            sb.append("${GS}(k${3.toChar()}${0.toChar()}${49.toChar()}${69.toChar()}${48.toChar()}")
            // Store QR code data
            sb.append("${GS}(k${pL.toChar()}${pH.toChar()}${49.toChar()}${80.toChar()}${48.toChar()}")
            sb.append(qrCodeUrl)
            // Print QR code
            sb.append("${GS}(k${3.toChar()}${0.toChar()}${49.toChar()}${81.toChar()}${48.toChar()}")
            sb.append("\n")
        }
        
        // Footer messages
        sb.append("${ESC}a${1.toChar()}")
        val footerText1 = fmt?.optString("footerText1", "Thank you for dining with us!")
        val footerText2 = fmt?.optString("footerText2", "")
        val footerText3 = fmt?.optString("footerText3", "")
        
        if (!footerText1.isNullOrEmpty()) {
            sb.append("\n$footerText1\n")
        }
        if (!footerText2.isNullOrEmpty()) {
            sb.append("$footerText2\n")
        }
        if (!footerText3.isNullOrEmpty()) {
            sb.append("$footerText3\n")
        }
        
        sb.append("\n\n\n")
        sb.append("${GS}V${66.toChar()}${3.toChar()}")
        
        // ═══════════════════════════════════════════════════════════════
        // LOGGING POINT 3: FUNCTION END - FINAL OUTPUT
        // ═══════════════════════════════════════════════════════════════
        val finalReceipt = sb.toString()
        val containsOrderNumber = finalReceipt.contains("Order: #")
        
        // Strip ESC/POS control codes for readable log output
        val readableReceipt = finalReceipt.replace(Regex("[\\x00-\\x1F]"), "")
        // Extract header section (first 400 chars where order number would appear)
        val headerSection = readableReceipt.take(400)
        
        Log.d(TAG, "═══════════════════════════════════════════════════════════════")
        Log.d(TAG, "[PRINT-RENDER] POINT 3: FUNCTION END")
        Log.d(TAG, "[PRINT-RENDER] jobId=$jobId")
        Log.d(TAG, "[PRINT-RENDER] showOrderNumber=$showOrderNumber containsOrderNumberLine=$containsOrderNumber")
        if (!showOrderNumber && containsOrderNumber) {
            Log.e(TAG, "[PRINT-RENDER] ❌ BUG CONFIRMED: showOrderNumber=false but Order line still present!")
        } else if (!showOrderNumber && !containsOrderNumber) {
            Log.d(TAG, "[PRINT-RENDER] ✅ CORRECT: showOrderNumber=false and Order line NOT present")
        } else if (showOrderNumber && containsOrderNumber) {
            Log.d(TAG, "[PRINT-RENDER] ✅ CORRECT: showOrderNumber=true and Order line IS present")
        }
        Log.d(TAG, "[PRINT-RENDER] FINAL_OUTPUT_START")
        Log.d(TAG, headerSection)
        Log.d(TAG, "[PRINT-RENDER] FINAL_OUTPUT_END")
        Log.d(TAG, "═══════════════════════════════════════════════════════════════")
        
        return finalReceipt.toByteArray(Charsets.UTF_8)
    }

    private fun markOrderAsPrinted(orderId: String) {
        val baseUrl = printerManager.getServerUrl()
        
        try {
            val url = URL("$baseUrl/api/orders/$orderId/printed")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            
            val output = OutputStreamWriter(conn.outputStream)
            output.write("{}")
            output.flush()
            output.close()
            
            val responseCode = conn.responseCode
            conn.disconnect()
            
            if (responseCode == 200) {
                Log.d(TAG, "Order $orderId marked as printed")
            } else {
                Log.e(TAG, "Failed to mark order as printed: $responseCode")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mark order as printed: ${e.message}")
        }
    }

    private fun fetchPendingBillPrints(): List<JSONObject> {
        val baseUrl = printerManager.getServerUrl()
        val restaurantId = printerManager.getRestaurantId()
        
        return try {
            val url = URL("$baseUrl/api/restaurants/$restaurantId/orders/pending-bill-prints")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Cache-Control", "no-cache")

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()
                conn.disconnect()
                
                val array = JSONArray(response)
                (0 until array.length()).map { array.getJSONObject(it) }
            } else {
                conn.disconnect()
                emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch pending bill prints: ${e.message}")
            emptyList()
        }
    }

    private fun fetchPendingTestPrints(): List<JSONObject> {
        val baseUrl = printerManager.getServerUrl()
        val restaurantId = printerManager.getRestaurantId()
        
        return try {
            val url = URL("$baseUrl/api/restaurants/$restaurantId/pending-test-prints")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Cache-Control", "no-cache")

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()
                conn.disconnect()
                
                val array = JSONArray(response)
                (0 until array.length()).map { array.getJSONObject(it) }
            } else {
                conn.disconnect()
                emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch pending test prints: ${e.message}")
            emptyList()
        }
    }

    private fun executeTestPrint(testPrint: JSONObject) {
        val testPrintId = testPrint.optString("id")
        val printerName = testPrint.optString("printerName", "Unknown")
        val ip = testPrint.optString("networkIp")
        val portStr = testPrint.optString("networkPort", "9100")
        val port = portStr.toIntOrNull() ?: 9100
        
        Log.d(TAG, "Executing test print $testPrintId to $printerName ($ip:$port)")
        
        if (ip.isEmpty()) {
            Log.e(TAG, "Test print has no IP address configured")
            markTestPrintComplete(testPrintId, "No IP address configured")
            return
        }
        
        try {
            // Build test receipt
            val receipt = buildTestReceipt(printerName, ip, port)
            
            // Send to printer
            val socket = Socket()
            socket.connect(java.net.InetSocketAddress(ip, port), 5000)
            socket.soTimeout = 5000
            
            val outputStream = socket.getOutputStream()
            outputStream.write(receipt)
            outputStream.flush()
            outputStream.close()
            socket.close()
            
            Log.d(TAG, "Test print sent successfully to $printerName")
            markTestPrintComplete(testPrintId, null)
        } catch (e: Exception) {
            Log.e(TAG, "Test print failed: ${e.message}")
            markTestPrintComplete(testPrintId, e.message ?: "Print failed")
        }
    }

    private fun buildTestReceipt(printerName: String, ip: String, port: Int): ByteArray {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val buffer = mutableListOf<Byte>()
        
        // ESC/POS commands
        val ESC: Byte = 0x1B
        val GS: Byte = 0x1D
        val LF: Byte = 0x0A
        
        // Initialize
        buffer.addAll(listOf(ESC, '@'.code.toByte()))
        
        // Center align
        buffer.addAll(listOf(ESC, 'a'.code.toByte(), 1))
        
        // Double height
        buffer.addAll(listOf(GS, '!'.code.toByte(), 0x10))
        buffer.addAll("RestoRank\n".toByteArray().toList())
        
        // Normal size
        buffer.addAll(listOf(GS, '!'.code.toByte(), 0x00))
        buffer.add(LF)
        
        // Bold on
        buffer.addAll(listOf(ESC, 'E'.code.toByte(), 1))
        buffer.addAll("*** TEST PRINT ***\n".toByteArray().toList())
        // Bold off
        buffer.addAll(listOf(ESC, 'E'.code.toByte(), 0))
        
        buffer.add(LF)
        buffer.addAll("Printer: $printerName\n".toByteArray().toList())
        buffer.addAll("IP: $ip:$port\n".toByteArray().toList())
        buffer.addAll("Time: $now\n".toByteArray().toList())
        buffer.add(LF)
        buffer.addAll("--------------------------------\n".toByteArray().toList())
        buffer.addAll("If you see this, printing works!\n".toByteArray().toList())
        buffer.addAll("--------------------------------\n".toByteArray().toList())
        buffer.add(LF)
        buffer.add(LF)
        buffer.add(LF)
        
        // Cut paper
        buffer.addAll(listOf(GS, 'V'.code.toByte(), 66, 0))
        
        return buffer.toByteArray()
    }

    private fun markTestPrintComplete(testPrintId: String, error: String?) {
        val baseUrl = printerManager.getServerUrl()
        
        try {
            val url = URL("$baseUrl/api/test-prints/$testPrintId/complete")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            
            val body = if (error != null) {
                """{"error": "${error.replace("\"", "\\\"")}" }"""
            } else {
                "{}"
            }
            
            val output = OutputStreamWriter(conn.outputStream)
            output.write(body)
            output.flush()
            output.close()
            
            val responseCode = conn.responseCode
            conn.disconnect()
            
            if (responseCode == 200) {
                Log.d(TAG, "Test print $testPrintId marked as ${if (error != null) "failed" else "complete"}")
            } else {
                Log.e(TAG, "Failed to mark test print complete: $responseCode")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mark test print complete: ${e.message}")
        }
    }

    private fun markBillAsPrinted(orderId: String) {
        val baseUrl = printerManager.getServerUrl()
        
        try {
            val url = URL("$baseUrl/api/orders/$orderId/bill-printed")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            
            val output = OutputStreamWriter(conn.outputStream)
            output.write("{}")
            output.flush()
            output.close()
            
            val responseCode = conn.responseCode
            conn.disconnect()
            
            if (responseCode == 200) {
                Log.d(TAG, "Bill for order $orderId marked as printed")
            } else {
                Log.e(TAG, "Failed to mark bill as printed: $responseCode")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mark bill as printed: ${e.message}")
        }
    }

    private fun printBill(order: JSONObject) {
        val orderId = order.optString("id", "")
        
        // Get printer info from the order (set by server)
        val printerIp = order.optString("printerIp", "")
        val printerPortStr = order.optString("printerPort", "9100")
        val printerPort = printerPortStr.toIntOrNull() ?: 9100
        val printerName = order.optString("printerName", "Default")
        
        if (printerIp.isEmpty()) {
            // Fallback to local printer list
            val allPrinters = printerManager.getPrinters().filter { it.isEnabled }
            if (allPrinters.isEmpty()) {
                Log.w(TAG, "No enabled printers configured for bill printing")
                return
            }
            val printer = allPrinters.first()
            
            try {
                val receipt = formatBillReceipt(order)
                printToThermal(printer.ip, printer.port, receipt)
                Log.d(TAG, "Bill printed for order $orderId to ${printer.name}")
                
                if (orderId.isNotEmpty()) {
                    markBillAsPrinted(orderId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to print bill to ${printer.name}: ${e.message}")
            }
            return
        }
        
        // Use printer info from server
        Log.d(TAG, "Printing bill for order $orderId to $printerName ($printerIp:$printerPort)")
        
        try {
            val receipt = formatBillReceipt(order)
            printToThermal(printerIp, printerPort, receipt)
            Log.d(TAG, "Bill printed for order $orderId to $printerName")
            
            // Mark bill as printed on the server
            if (orderId.isNotEmpty()) {
                markBillAsPrinted(orderId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to print bill to $printerName: ${e.message}")
        }
    }

    /**
     * DEPRECATED: Legacy bill receipt formatter.
     * Redirects to formatBillFromJob for SINGLE SOURCE OF TRUTH.
     * All bill rendering MUST go through formatBillFromJob.
     */
    private fun formatBillReceipt(order: JSONObject): ByteArray {
        Log.d(TAG, "[PRINT-RENDER-LEGACY] formatBillReceipt called - REDIRECTING to formatBillFromJob")
        
        // Convert legacy order format to job format for single source of truth
        val job = JSONObject()
        job.put("id", order.optString("id", "LEGACY"))
        job.put("orderId", order.optString("id", "N/A"))
        job.put("orderType", order.optString("orderType", order.optString("type", "Dine-in")))
        job.put("tableName", order.optString("tableName", ""))
        job.put("customerName", order.optString("customerName", ""))
        job.put("restaurantName", order.optString("restaurantName", "Restaurant"))
        job.put("restaurantId", order.optString("restaurantId", "UNKNOWN"))
        job.put("items", order.optJSONArray("items") ?: JSONArray())
        job.put("total", order.optString("total", "0"))
        job.put("paymentMethod", order.optString("paymentMethod", ""))
        job.put("type", "bill")
        
        // Pass through formatSettings if present
        val fmt = order.optJSONObject("formatSettings")
        if (fmt != null) {
            job.put("formatSettings", fmt)
        }
        
        // Use the SINGLE SOURCE OF TRUTH renderer
        return formatBillFromJob(job)
    }
    
    // Legacy bill receipt code REMOVED - all bill rendering now uses formatBillFromJob
    // This ensures SINGLE SOURCE OF TRUTH for bill rendering

    private fun printOrder(order: JSONObject) {
        val allPrinters = printerManager.getPrinters().filter { it.isEnabled }
        if (allPrinters.isEmpty()) {
            Log.w(TAG, "No enabled printers configured")
            return
        }

        val orderId = order.optString("id", "")
        val items = order.optJSONArray("items") ?: JSONArray()
        var printedSuccessfully = false
        
        handler.post {
            voiceManager.speakKotOrder(order, repeatOnce = true)
        }
        
        // Group items by printer
        val printerItemsMap = mutableMapOf<String, MutableList<JSONObject>>()
        val unassignedItems = mutableListOf<JSONObject>()
        
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            // Check for single printerId (new format) or printerIds array (legacy)
            val printerId = item.optString("printerId", "")
            val printerIds = item.optJSONArray("printerIds")
            
            if (printerId.isNotEmpty()) {
                // New format: single printerId
                printerItemsMap.getOrPut(printerId) { mutableListOf() }.add(item)
            } else if (printerIds != null && printerIds.length() > 0) {
                // Legacy format: printerIds array
                for (j in 0 until printerIds.length()) {
                    val pid = printerIds.optString(j)
                    if (pid.isNotEmpty()) {
                        printerItemsMap.getOrPut(pid) { mutableListOf() }.add(item)
                    }
                }
            } else {
                // No assigned printers - add to unassigned list
                unassignedItems.add(item)
            }
        }
        
        // Print items to their assigned printers
        printerItemsMap.forEach { (printerId, printerItems) ->
            val printer = allPrinters.find { it.id == printerId }
            if (printer != null) {
                try {
                    val receipt = formatReceiptForItems(order, printerItems, printer.name)
                    printToThermal(printer.ip, printer.port, receipt)
                    Log.d(TAG, "Printed ${printerItems.size} items to ${printer.name}")
                    printedSuccessfully = true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to print to ${printer.name}: ${e.message}")
                }
            }
        }
        
        // Print unassigned items to ALL enabled printers
        if (unassignedItems.isNotEmpty()) {
            allPrinters.forEach { printer ->
                try {
                    val receipt = formatReceiptForItems(order, unassignedItems, printer.name)
                    printToThermal(printer.ip, printer.port, receipt)
                    Log.d(TAG, "Printed ${unassignedItems.size} unassigned items to ${printer.name}")
                    printedSuccessfully = true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to print to ${printer.name}: ${e.message}")
                }
            }
        }
        
        // Mark order as printed on the server
        if (printedSuccessfully && orderId.isNotEmpty()) {
            markOrderAsPrinted(orderId)
        }
    }

    private fun formatReceiptForItems(order: JSONObject, items: List<JSONObject>, printerName: String): ByteArray {
        val orderId = order.optString("id", "N/A").takeLast(6)
        val orderType = order.optString("orderType", order.optString("type", "Dine-in"))
        val tableName = order.optString("tableName", "")
        val restaurantName = order.optString("restaurantName", "Restaurant")
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val sb = StringBuilder()
        
        // ESC/POS commands
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        
        // Initialize printer
        sb.append("${ESC}@")
        
        // Center align
        sb.append("${ESC}a${1.toChar()}")
        
        // Bold on, double height
        sb.append("${ESC}E${1.toChar()}")
        sb.append("${GS}!${0x10.toChar()}")
        sb.append("$restaurantName\n")
        sb.append("${GS}!${0.toChar()}")
        sb.append("$printerName\n")
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("================================\n")
        
        // Left align
        sb.append("${ESC}a${0.toChar()}")
        
        sb.append("Order: #$orderId\n")
        sb.append("Type: $orderType\n")
        if (tableName.isNotEmpty()) {
            sb.append("Table: $tableName\n")
        }
        sb.append("Time: $time\n")
        
        sb.append("--------------------------------\n")
        
        // Items
        sb.append("${ESC}E${1.toChar()}")
        var itemTotal = 0.0
        items.forEach { item ->
            val name = item.optString("name", "Item")
            val qty = item.optInt("quantity", 1)
            val price = item.optDouble("price", 0.0)
            sb.append("${qty}x $name\n")
            sb.append("   RM %.2f\n".format(price * qty))
            itemTotal += price * qty
            
            val notes = item.optString("notes", "")
            if (notes.isNotEmpty()) {
                sb.append("   > $notes\n")
            }
        }
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("================================\n")
        
        // Total for these items
        sb.append("${ESC}E${1.toChar()}")
        sb.append("Subtotal: RM %.2f\n".format(itemTotal))
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("\n\n\n")
        
        // Cut paper
        sb.append("${GS}V${66.toChar()}${3.toChar()}")
        
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun formatReceipt(order: JSONObject): ByteArray {
        val orderId = order.optString("id", "N/A").takeLast(6)
        val orderType = order.optString("orderType", order.optString("type", "Dine-in"))
        val tableName = order.optString("tableName", "")
        val restaurantName = order.optString("restaurantName", "Restaurant")
        val items = order.optJSONArray("items") ?: JSONArray()
        val total = order.optDouble("total", 0.0)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        val sb = StringBuilder()
        
        // ESC/POS commands
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        
        // Initialize printer
        sb.append("${ESC}@")
        
        // Center align
        sb.append("${ESC}a${1.toChar()}")
        
        // Bold on, double height
        sb.append("${ESC}E${1.toChar()}")
        sb.append("${GS}!${0x10.toChar()}")
        sb.append("$restaurantName\n")
        sb.append("${GS}!${0.toChar()}")
        sb.append("Kitchen Ticket\n")
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("================================\n")
        
        // Left align
        sb.append("${ESC}a${0.toChar()}")
        
        sb.append("Order: #$orderId\n")
        sb.append("Type: $orderType\n")
        if (tableName.isNotEmpty()) {
            sb.append("Table: $tableName\n")
        }
        sb.append("Time: $time\n")
        
        sb.append("--------------------------------\n")
        
        // Items
        sb.append("${ESC}E${1.toChar()}")
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val name = item.optString("name", "Item")
            val qty = item.optInt("quantity", 1)
            val price = item.optDouble("price", 0.0)
            sb.append("${qty}x $name\n")
            sb.append("   RM %.2f\n".format(price * qty))
            
            val notes = item.optString("notes", "")
            if (notes.isNotEmpty()) {
                sb.append("   > $notes\n")
            }
        }
        sb.append("${ESC}E${0.toChar()}")
        
        sb.append("================================\n")
        
        // Right align for total
        sb.append("${ESC}a${2.toChar()}")
        sb.append("${ESC}E${1.toChar()}")
        sb.append("TOTAL: RM %.2f\n".format(total))
        sb.append("${ESC}E${0.toChar()}")
        
        // Feed and cut
        sb.append("\n\n\n")
        sb.append("${GS}V${1.toChar()}")
        
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun printToThermal(ip: String, port: Int, data: ByteArray) {
        var retries = 3
        var lastException: Exception? = null
        
        while (retries > 0) {
            val socket = Socket()
            try {
                socket.connect(java.net.InetSocketAddress(ip, port), 5000)
                socket.soTimeout = 5000
                val output = socket.getOutputStream()
                output.write(data)
                output.flush()
                socket.close()
                return // Success
            } catch (e: Exception) {
                lastException = e
                retries--
                Log.w(TAG, "Print attempt failed, retries left: $retries - ${e.message}")
                try { socket.close() } catch (ignored: Exception) {}
                if (retries > 0) {
                    Thread.sleep(1000) // Wait 1 second before retry
                }
            }
        }
        
        throw lastException ?: Exception("Failed to print after retries")
    }
}
