package ai.restorank.bridge

import ai.restorank.restorankai2pos.R
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class BridgeSettingsActivity : AppCompatActivity() {

    private lateinit var printerManager: PrinterManager
    private val executor = Executors.newSingleThreadExecutor()
    
    // Views
    private lateinit var txtDeviceId: TextView
    private lateinit var txtCurrentRestaurant: TextView
    private lateinit var txtCurrentLocation: TextView
    private lateinit var btnSelectRestaurant: Button
    private lateinit var btnSelectLocation: Button
    private lateinit var btnSyncFromWeb: Button
    private lateinit var btnSyncToWeb: Button
    
    private lateinit var switchKitchenSound: SwitchCompat
    private lateinit var switchKitchenTts: SwitchCompat
    private lateinit var switchVibration: SwitchCompat
    private lateinit var switchAutoDrawer: SwitchCompat
    private lateinit var switchAutoPrint: SwitchCompat
    
    private lateinit var layoutRoleMappings: LinearLayout
    
    private lateinit var btnTestKitchen: Button
    private lateinit var btnTestBill: Button
    private lateinit var btnTestReceipt: Button
    private lateinit var btnTestDrawer: Button
    private lateinit var btnTestVoice: Button
    private lateinit var btnRestartService: Button
    
    private var voiceManager: VoiceManager? = null
    
    private lateinit var txtLastError: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bridge_settings)
        
        printerManager = PrinterManager(this)
        initViews()
        loadSettings()
        updateUI()
    }

    private fun initViews() {
        txtDeviceId = findViewById(R.id.txtDeviceId)
        txtCurrentRestaurant = findViewById(R.id.txtCurrentRestaurant)
        txtCurrentLocation = findViewById(R.id.txtCurrentLocation)
        btnSelectRestaurant = findViewById(R.id.btnSelectRestaurant)
        btnSelectLocation = findViewById(R.id.btnSelectLocation)
        btnSyncFromWeb = findViewById(R.id.btnSyncFromWeb)
        btnSyncToWeb = findViewById(R.id.btnSyncToWeb)
        
        switchKitchenSound = findViewById(R.id.switchKitchenSound)
        switchKitchenTts = findViewById(R.id.switchKitchenTts)
        switchVibration = findViewById(R.id.switchVibration)
        switchAutoDrawer = findViewById(R.id.switchAutoDrawer)
        switchAutoPrint = findViewById(R.id.switchAutoPrint)
        
        layoutRoleMappings = findViewById(R.id.layoutRoleMappings)
        
        btnTestKitchen = findViewById(R.id.btnTestKitchen)
        btnTestBill = findViewById(R.id.btnTestBill)
        btnTestReceipt = findViewById(R.id.btnTestReceipt)
        btnTestDrawer = findViewById(R.id.btnTestDrawer)
        btnTestVoice = findViewById(R.id.btnTestVoice)
        btnRestartService = findViewById(R.id.btnRestartService)
        
        voiceManager = VoiceManager(this)
        
        txtLastError = findViewById(R.id.txtLastError)
        
        // Back button
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        
        // Device Printers button
        findViewById<Button>(R.id.btnDevicePrinters).setOnClickListener {
            startActivity(Intent(this, PrinterSettingsActivity::class.java))
        }
        
        // Sync buttons
        btnSyncFromWeb.setOnClickListener { syncFromWeb() }
        btnSyncToWeb.setOnClickListener { syncToWeb() }
        
        // Restaurant/Location selectors
        btnSelectRestaurant.setOnClickListener { showRestaurantSelector() }
        btnSelectLocation.setOnClickListener { showLocationSelector() }
        
        // Toggle switches
        switchKitchenSound.setOnCheckedChangeListener { _, isChecked ->
            printerManager.setKitchenSoundEnabled(isChecked)
            showToast(if (isChecked) "Kitchen Sound ON" else "Kitchen Sound OFF")
        }
        
        switchKitchenTts.setOnCheckedChangeListener { _, isChecked ->
            printerManager.setKitchenTtsEnabled(isChecked)
            showToast(if (isChecked) "Kitchen TTS ON" else "Kitchen TTS OFF")
        }
        
        switchVibration.setOnCheckedChangeListener { _, isChecked ->
            printerManager.setVibrationEnabled(isChecked)
        }
        
        switchAutoDrawer.setOnCheckedChangeListener { _, isChecked ->
            printerManager.setAutoDrawerOnCash(isChecked)
        }
        
        switchAutoPrint.setOnCheckedChangeListener { _, isChecked ->
            printerManager.setAutoPrintEnabled(isChecked)
            if (isChecked) {
                startService(Intent(this, PrintService::class.java))
            }
        }
        
        // Test buttons
        btnTestKitchen.setOnClickListener { testPrintRole(PrinterRole.KITCHEN, "Kitchen") }
        btnTestBill.setOnClickListener { testPrintRole(PrinterRole.BILL, "Bill") }
        btnTestReceipt.setOnClickListener { testPrintRole(PrinterRole.RECEIPT, "Receipt") }
        btnTestDrawer.setOnClickListener { testDrawer() }
        btnTestVoice.setOnClickListener { testVoice() }
        
        btnRestartService.setOnClickListener {
            stopService(Intent(this, PrintService::class.java))
            startService(Intent(this, PrintService::class.java))
            showToast("Print Service Restarted")
        }
    }

    private fun loadSettings() {
        switchKitchenSound.isChecked = printerManager.isKitchenSoundEnabled()
        switchKitchenTts.isChecked = printerManager.isKitchenTtsEnabled()
        switchVibration.isChecked = printerManager.isVibrationEnabled()
        switchAutoDrawer.isChecked = printerManager.isAutoDrawerOnCash()
        switchAutoPrint.isChecked = printerManager.isAutoPrintEnabled()
    }

    private fun updateUI() {
        // Device ID (full ID for admin to copy)
        txtDeviceId.text = printerManager.getDeviceId()
        
        // Pairing status determines what to show
        val isPaired = printerManager.isPaired()
        val restaurantName = printerManager.getPairedRestaurantName()
        val locationName = printerManager.getPairedLocationName()
        val pairingError = printerManager.getPairingError()
        
        if (isPaired && restaurantName.isNotEmpty()) {
            // Paired - show server-assigned values (read-only)
            txtCurrentRestaurant.text = restaurantName
            txtCurrentRestaurant.setTextColor(0xFF10B981.toInt()) // Green
            txtCurrentLocation.text = locationName.ifEmpty { "Default" }
            txtCurrentLocation.setTextColor(0xFF10B981.toInt()) // Green
            
            // Disable selection buttons - pairing is controlled by admin
            btnSelectRestaurant.isEnabled = false
            btnSelectRestaurant.alpha = 0.5f
            btnSelectRestaurant.text = "Paired"
            btnSelectLocation.isEnabled = false
            btnSelectLocation.alpha = 0.5f
            btnSelectLocation.text = "Paired"
            
            // Hide sync-to-web (can't change assignment)
            btnSyncToWeb.visibility = View.GONE
            
            txtLastError.text = ""
            txtLastError.visibility = View.GONE
        } else {
            // Not paired - show error message
            txtCurrentRestaurant.text = "(Not Paired)"
            txtCurrentRestaurant.setTextColor(0xFFEF4444.toInt()) // Red
            txtCurrentLocation.text = "(Not Paired)"
            txtCurrentLocation.setTextColor(0xFFEF4444.toInt()) // Red
            
            // Disable selection buttons - must be paired by admin first
            btnSelectRestaurant.isEnabled = false
            btnSelectRestaurant.alpha = 0.5f
            btnSelectRestaurant.text = "Not Paired"
            btnSelectLocation.isEnabled = false
            btnSelectLocation.alpha = 0.5f
            btnSelectLocation.text = "Not Paired"
            
            // Hide sync-to-web
            btnSyncToWeb.visibility = View.GONE
            
            // Show pairing instructions
            val errorMsg = pairingError.ifEmpty { 
                "Device not paired. Ask your admin to add this device in the web dashboard:\nSystem → Bridge Devices → Pair Device\n\nDevice ID: ${printerManager.getDeviceId()}"
            }
            txtLastError.text = errorMsg
            txtLastError.setTextColor(0xFFEF4444.toInt())
            txtLastError.visibility = View.VISIBLE
        }
        
        // Update role mappings display
        updateRoleMappingsUI()
    }

    private fun updateRoleMappingsUI() {
        layoutRoleMappings.removeAllViews()
        
        val printers = printerManager.getDevicePrinters()
        val mappings = printerManager.getRoleMappingsForCurrentContext()
        
        val roles = listOf(
            PrinterRole.KITCHEN to "Kitchen",
            PrinterRole.BILL to "Bill",
            PrinterRole.RECEIPT to "Receipt",
            PrinterRole.DRAWER to "Drawer"
        )
        
        for ((role, roleName) in roles) {
            val mapping = mappings.firstOrNull { it.role == role }
            val printer = if (mapping != null) printerManager.getDevicePrinterById(mapping.printerId) else null
            
            val row = layoutInflater.inflate(R.layout.item_role_mapping, layoutRoleMappings, false)
            val txtRole = row.findViewById<TextView>(R.id.txtRole)
            val txtPrinter = row.findViewById<TextView>(R.id.txtPrinter)
            val btnChange = row.findViewById<Button>(R.id.btnChange)
            
            txtRole.text = roleName
            txtPrinter.text = printer?.nickname ?: "(Not assigned)"
            txtPrinter.setTextColor(if (printer != null) 0xFF10B981.toInt() else 0xFFEF4444.toInt())
            
            btnChange.setOnClickListener {
                showPrinterSelectorForRole(role, roleName)
            }
            
            layoutRoleMappings.addView(row)
        }
    }

    private fun showRestaurantSelector() {
        val restaurants = printerManager.getRestaurants()
        if (restaurants.isEmpty()) {
            showToast("No restaurants found. Sync from web first.")
            return
        }
        
        val names = restaurants.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Restaurant")
            .setItems(names) { _, which ->
                val selected = restaurants[which]
                printerManager.setCurrentRestaurantId(selected.id)
                // Reset location when restaurant changes
                printerManager.setCurrentLocationId("")
                updateUI()
                showToast("Restaurant: ${selected.name}")
            }
            .show()
    }

    private fun showLocationSelector() {
        val currentRestId = printerManager.getCurrentRestaurantId()
        val restaurants = printerManager.getRestaurants()
        val currentRest = restaurants.firstOrNull { it.id == currentRestId }
        
        if (currentRest == null || currentRest.locations.isEmpty()) {
            showToast("Select a restaurant first or no locations available")
            return
        }
        
        val names = listOf("Default") + currentRest.locations.map { it.name }
        AlertDialog.Builder(this)
            .setTitle("Select Location")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == 0) {
                    printerManager.setCurrentLocationId("")
                    showToast("Location: Default")
                } else {
                    val selected = currentRest.locations[which - 1]
                    printerManager.setCurrentLocationId(selected.id)
                    showToast("Location: ${selected.name}")
                }
                updateUI()
            }
            .show()
    }

    private fun showPrinterSelectorForRole(role: PrinterRole, roleName: String) {
        val printers = printerManager.getDevicePrinters()
        if (printers.isEmpty()) {
            showToast("No printers configured. Add printers first.")
            startActivity(Intent(this, PrinterSettingsActivity::class.java))
            return
        }
        
        val names = listOf("(None)") + printers.map { it.nickname }
        AlertDialog.Builder(this)
            .setTitle("$roleName Printer")
            .setItems(names.toTypedArray()) { _, which ->
                val restaurantId = printerManager.getCurrentRestaurantId()
                val locationId = printerManager.getCurrentLocationId()
                
                if (which == 0) {
                    printerManager.setRoleMapping(restaurantId, locationId, role, "")
                    showToast("$roleName: Unassigned")
                } else {
                    val selected = printers[which - 1]
                    printerManager.setRoleMapping(restaurantId, locationId, role, selected.id)
                    showToast("$roleName: ${selected.nickname}")
                }
                updateUI()
            }
            .show()
    }

    private fun testPrintRole(role: PrinterRole, roleName: String) {
        val printer = printerManager.getPrinterForRole(role)
        if (printer == null) {
            setLastError("No $roleName printer assigned for this location")
            showToast("No $roleName printer assigned")
            return
        }
        
        btnTestKitchen.isEnabled = false
        btnTestBill.isEnabled = false
        btnTestReceipt.isEnabled = false
        showToast("Testing $roleName printer...")
        
        executor.execute {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(printer.ip, printer.port), 5000)
                
                val receipt = when (role) {
                    PrinterRole.KITCHEN -> buildTestKitchenReceipt(printer.nickname)
                    PrinterRole.BILL -> buildTestBillReceipt(printer.nickname)
                    PrinterRole.RECEIPT -> buildTestPaymentReceipt(printer.nickname)
                    else -> buildTestReceipt(printer.nickname)
                }
                
                socket.getOutputStream().write(receipt)
                socket.close()
                
                runOnUiThread {
                    btnTestKitchen.isEnabled = true
                    btnTestBill.isEnabled = true
                    btnTestReceipt.isEnabled = true
                    setLastError(null)
                    showToast("$roleName test sent to ${printer.nickname}")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    btnTestKitchen.isEnabled = true
                    btnTestBill.isEnabled = true
                    btnTestReceipt.isEnabled = true
                    setLastError("$roleName test failed: ${e.message}")
                    showToast("Test failed: ${e.message}")
                }
            }
        }
    }

    private fun testDrawer() {
        val printer = printerManager.getPrinterForRole(PrinterRole.DRAWER)
        if (printer == null) {
            setLastError("No Drawer printer assigned for this location")
            showToast("No Drawer printer assigned")
            return
        }
        
        btnTestDrawer.isEnabled = false
        showToast("Opening drawer on ${printer.nickname}...")
        
        executor.execute {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(printer.ip, printer.port), 5000)
                
                // ESC/POS command to open cash drawer
                val drawerCommand = byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())
                socket.getOutputStream().write(drawerCommand)
                socket.close()
                
                runOnUiThread {
                    btnTestDrawer.isEnabled = true
                    setLastError(null)
                    showToast("Drawer opened!")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    btnTestDrawer.isEnabled = true
                    setLastError("Drawer test failed: ${e.message}")
                    showToast("Drawer failed: ${e.message}")
                }
            }
        }
    }
    
    private fun testVoice() {
        btnTestVoice.isEnabled = false
        showToast("Testing voice...")
        
        // Play beep first
        voiceManager?.playBeep()
        
        // Then speak test message after a short delay
        android.os.Handler(mainLooper).postDelayed({
            voiceManager?.let { vm ->
                // Create a test order JSON for the voice test
                val testOrder = org.json.JSONObject().apply {
                    put("tableName", "Test")
                    put("type", "dine-in")
                    val items = org.json.JSONArray().apply {
                        put(org.json.JSONObject().apply {
                            put("name", "Test Item")
                            put("quantity", 2)
                        })
                    }
                    put("items", items)
                }
                vm.speakKotOrder(testOrder, repeatOnce = false)
            }
            btnTestVoice.isEnabled = true
            showToast("Voice test sent!")
        }, 500)
    }

    private fun buildTestReceipt(printerName: String): ByteArray {
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        
        return buildString {
            append("${ESC}@")
            append("${ESC}a${1.toChar()}")
            append("${ESC}E${1.toChar()}")
            append("RESTORANK BRIDGE\n")
            append("${ESC}E${0.toChar()}")
            append("Test Print\n")
            append("================================\n")
            append("${ESC}a${0.toChar()}")
            append("Printer: $printerName\n")
            append("Time: $time\n")
            append("================================\n")
            append("${ESC}a${1.toChar()}")
            append("Printer is working!\n")
            append("\n\n\n")
            append("${GS}V${1.toChar()}")
        }.toByteArray()
    }

    private fun buildTestKitchenReceipt(printerName: String): ByteArray {
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        
        return buildString {
            append("${ESC}@")
            append("${ESC}a${1.toChar()}")
            append("${ESC}E${1.toChar()}")
            append("${GS}!${0x10.toChar()}")
            append("KITCHEN ORDER\n")
            append("${GS}!${0.toChar()}")
            append("${ESC}E${0.toChar()}")
            append("================================\n")
            append("${ESC}a${0.toChar()}")
            append("Order: #TEST01\n")
            append("Type: Dine-in\n")
            append("Table: TEST TABLE\n")
            append("Time: $time\n")
            append("--------------------------------\n")
            append("${ESC}E${1.toChar()}")
            append("2x Nasi Lemak\n")
            append("${ESC}E${0.toChar()}")
            append("   + Extra Sambal\n")
            append("   NOTE: Less spicy\n")
            append("${ESC}E${1.toChar()}")
            append("1x Teh Tarik\n")
            append("${ESC}E${0.toChar()}")
            append("--------------------------------\n")
            append("Printer: $printerName\n")
            append("\n\n\n")
            append("${GS}V${66.toChar()}${3.toChar()}")
        }.toByteArray()
    }

    private fun buildTestBillReceipt(printerName: String): ByteArray {
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        
        return buildString {
            append("${ESC}@")
            append("${ESC}a${1.toChar()}")
            append("${ESC}E${1.toChar()}")
            append("${GS}!${0x10.toChar()}")
            append("BILL\n")
            append("${GS}!${0.toChar()}")
            append("${ESC}E${0.toChar()}")
            append("================================\n")
            append("${ESC}a${0.toChar()}")
            append("Order: #TEST01\n")
            append("Table: TEST TABLE\n")
            append("Date: $time\n")
            append("--------------------------------\n")
            append("2x Nasi Lemak       RM 12.00\n")
            append("1x Teh Tarik        RM  3.50\n")
            append("--------------------------------\n")
            append("Subtotal:           RM 15.50\n")
            append("Tax (6%):           RM  0.93\n")
            append("${ESC}E${1.toChar()}")
            append("TOTAL:              RM 16.43\n")
            append("${ESC}E${0.toChar()}")
            append("================================\n")
            append("${ESC}a${1.toChar()}")
            append("Please pay at counter\n")
            append("Printer: $printerName\n")
            append("\n\n\n")
            append("${GS}V${66.toChar()}${3.toChar()}")
        }.toByteArray()
    }

    private fun buildTestPaymentReceipt(printerName: String): ByteArray {
        val ESC = 0x1B.toChar()
        val GS = 0x1D.toChar()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        
        return buildString {
            append("${ESC}@")
            append("${ESC}a${1.toChar()}")
            append("${ESC}E${1.toChar()}")
            append("${GS}!${0x10.toChar()}")
            append("RECEIPT\n")
            append("${GS}!${0.toChar()}")
            append("${ESC}E${0.toChar()}")
            append("================================\n")
            append("${ESC}a${0.toChar()}")
            append("Order: #TEST01\n")
            append("Table: TEST TABLE\n")
            append("Date: $time\n")
            append("--------------------------------\n")
            append("2x Nasi Lemak       RM 12.00\n")
            append("1x Teh Tarik        RM  3.50\n")
            append("--------------------------------\n")
            append("Subtotal:           RM 15.50\n")
            append("Tax (6%):           RM  0.93\n")
            append("${ESC}E${1.toChar()}")
            append("TOTAL:              RM 16.43\n")
            append("${ESC}E${0.toChar()}")
            append("================================\n")
            append("Payment: CASH\n")
            append("Paid:               RM 20.00\n")
            append("Change:             RM  3.57\n")
            append("================================\n")
            append("${ESC}a${1.toChar()}")
            append("${ESC}E${1.toChar()}")
            append("*** PAID ***\n")
            append("${ESC}E${0.toChar()}")
            append("Transaction: TEST-TXN-001\n")
            append("Printer: $printerName\n")
            append("Thank you!\n")
            append("\n\n\n")
            append("${GS}V${66.toChar()}${3.toChar()}")
        }.toByteArray()
    }

    private fun syncFromWeb() {
        btnSyncFromWeb.isEnabled = false
        btnSyncFromWeb.text = "Syncing..."
        
        executor.execute {
            val result = printerManager.syncFromServer()
            runOnUiThread {
                btnSyncFromWeb.isEnabled = true
                btnSyncFromWeb.text = "Sync from Web"
                
                if (result.isSuccess) {
                    setLastError(null)
                    showToast(result.getOrNull() ?: "Synced!")
                    updateUI()
                } else {
                    val error = result.exceptionOrNull()?.message ?: "Unknown error"
                    // Handle pairing errors specially
                    if (error.startsWith("NOT_PAIRED")) {
                        showToast("Device not paired")
                    } else {
                        showToast("Sync failed: $error")
                    }
                    // Always updateUI to show current pairing status
                    updateUI()
                }
            }
        }
    }

    private fun syncToWeb() {
        btnSyncToWeb.isEnabled = false
        btnSyncToWeb.text = "Syncing..."
        
        executor.execute {
            val result = printerManager.syncToServer()
            runOnUiThread {
                btnSyncToWeb.isEnabled = true
                btnSyncToWeb.text = "Sync to Web"
                
                if (result.isSuccess) {
                    val syncResult = result.getOrNull()!!
                    setLastError(null)
                    showToast(syncResult.message)
                } else {
                    setLastError("Sync failed: ${result.exceptionOrNull()?.message}")
                    showToast("Sync failed")
                }
            }
        }
    }

    private fun setLastError(error: String?) {
        if (error != null) {
            txtLastError.text = error
            txtLastError.visibility = View.VISIBLE
        } else {
            txtLastError.visibility = View.GONE
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        updateUI()
    }
    
    override fun onDestroy() {
        voiceManager?.shutdown()
        voiceManager = null
        super.onDestroy()
    }
}
