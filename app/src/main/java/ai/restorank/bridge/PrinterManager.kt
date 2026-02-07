package ai.restorank.bridge

import android.content.Context
import android.content.SharedPreferences
import android.os.Vibrator
import android.os.VibrationEffect
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.*
import java.util.concurrent.ConcurrentHashMap

enum class PrinterRole {
    KITCHEN,    // Kitchen Order Ticket
    BILL,       // Bill printing (pre-payment)
    RECEIPT,    // Receipt printing (post-payment)
    REVIEW,     // Review slip printing
    DRAWER      // Cash drawer attached
}

enum class ConnectionType {
    NETWORK,    // IP:port
    USB,        // USB connection
    BLUETOOTH   // Bluetooth
}

enum class PaperWidth(val mm: Int, val chars: Int) {
    WIDTH_58MM(58, 32),
    WIDTH_80MM(80, 48)
}

data class DevicePrinter(
    val id: String,
    val nickname: String,
    val connectionType: ConnectionType = ConnectionType.NETWORK,
    val ip: String = "",
    val port: Int = 9100,
    val bluetoothAddress: String = "",
    val paperWidth: PaperWidth = PaperWidth.WIDTH_80MM,
    val isOnline: Boolean = false,
    val lastSeen: Long = 0
)

data class RoleMapping(
    val restaurantId: String,
    val locationId: String,
    val deviceId: String,
    val role: PrinterRole,
    val printerId: String  // local_printer_id
)

data class Restaurant(
    val id: String,
    val name: String,
    val locations: List<Location> = emptyList()
)

data class Location(
    val id: String,
    val name: String
)

data class SyncResult(
    val created: Int,
    val skipped: Int,
    val message: String
)

class PrinterManager(private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val printerStatus = ConcurrentHashMap<String, Boolean>()
    
    companion object {
        const val PREF_NAME = "printer_config_v2"
        const val KEY_DEVICE_PRINTERS = "device_printers"
        const val KEY_ROLE_MAPPINGS = "role_mappings"
        const val KEY_RESTAURANTS = "restaurants"
        const val KEY_CURRENT_RESTAURANT_ID = "current_restaurant_id"
        const val KEY_CURRENT_LOCATION_ID = "current_location_id"
        const val KEY_AUTO_PRINT = "auto_print_enabled"
        const val KEY_POLL_INTERVAL = "poll_interval"
        const val KEY_LAST_ORDER_ID = "last_order_id"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_VIBRATION_ENABLED = "vibration_enabled"
        const val KEY_KITCHEN_SOUND_ENABLED = "kitchen_sound_enabled"
        const val KEY_KITCHEN_TTS_ENABLED = "kitchen_tts_enabled"
        const val KEY_AUTO_DRAWER_CASH = "auto_drawer_cash"
        const val KEY_KOT_COPIES = "kot_copies"
        const val KEY_BILL_COPIES = "bill_copies"
        const val KEY_GLOBAL_FONT_SIZE = "global_font_size"
        const val KEY_IS_PAIRED = "is_paired"
        const val KEY_PAIRED_RESTAURANT_NAME = "paired_restaurant_name"
        const val KEY_PAIRED_LOCATION_NAME = "paired_location_name"
        const val KEY_PAIRING_ERROR = "pairing_error"
        const val DEFAULT_SERVER_URL = "https://restorank.ai"
    }
    
    // Pairing status methods
    fun isPaired(): Boolean {
        return prefs.getBoolean(KEY_IS_PAIRED, false)
    }
    
    fun getPairedRestaurantName(): String {
        return prefs.getString(KEY_PAIRED_RESTAURANT_NAME, "") ?: ""
    }
    
    fun getPairedLocationName(): String {
        return prefs.getString(KEY_PAIRED_LOCATION_NAME, "") ?: ""
    }
    
    fun getPairingError(): String {
        return prefs.getString(KEY_PAIRING_ERROR, "") ?: ""
    }
    
    private fun setPairingStatus(isPaired: Boolean, restaurantName: String = "", locationName: String = "", error: String = "") {
        prefs.edit()
            .putBoolean(KEY_IS_PAIRED, isPaired)
            .putString(KEY_PAIRED_RESTAURANT_NAME, restaurantName)
            .putString(KEY_PAIRED_LOCATION_NAME, locationName)
            .putString(KEY_PAIRING_ERROR, error)
            .apply()
    }

    fun getDeviceId(): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: UUID.randomUUID().toString()
    }

    fun getCurrentRestaurantId(): String {
        return prefs.getString(KEY_CURRENT_RESTAURANT_ID, "") ?: ""
    }

    fun setCurrentRestaurantId(id: String) {
        prefs.edit().putString(KEY_CURRENT_RESTAURANT_ID, id).apply()
    }

    fun getCurrentLocationId(): String {
        return prefs.getString(KEY_CURRENT_LOCATION_ID, "") ?: ""
    }

    fun setCurrentLocationId(id: String) {
        prefs.edit().putString(KEY_CURRENT_LOCATION_ID, id).apply()
    }

    fun getServerUrl(): String {
        return prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
    }

    fun setServerUrl(url: String) {
        prefs.edit().putString(KEY_SERVER_URL, url).apply()
    }

    // ==================== DEVICE PRINTERS (device-level) ====================

    fun getDevicePrinters(): List<DevicePrinter> {
        val json = prefs.getString(KEY_DEVICE_PRINTERS, "[]") ?: "[]"
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                val connType = try { 
                    ConnectionType.valueOf(obj.optString("connectionType", "NETWORK")) 
                } catch (e: Exception) { 
                    ConnectionType.NETWORK 
                }
                val paperWidth = try { 
                    PaperWidth.valueOf(obj.optString("paperWidth", "WIDTH_80MM")) 
                } catch (e: Exception) { 
                    PaperWidth.WIDTH_80MM 
                }
                
                DevicePrinter(
                    id = obj.getString("id"),
                    nickname = obj.getString("nickname"),
                    connectionType = connType,
                    ip = obj.optString("ip", ""),
                    port = obj.optInt("port", 9100),
                    bluetoothAddress = obj.optString("bluetoothAddress", ""),
                    paperWidth = paperWidth,
                    isOnline = printerStatus[obj.getString("id")] ?: false,
                    lastSeen = obj.optLong("lastSeen", 0)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveDevicePrinters(printers: List<DevicePrinter>) {
        val array = JSONArray()
        printers.forEach { printer ->
            val obj = JSONObject().apply {
                put("id", printer.id)
                put("nickname", printer.nickname)
                put("connectionType", printer.connectionType.name)
                put("ip", printer.ip)
                put("port", printer.port)
                put("bluetoothAddress", printer.bluetoothAddress)
                put("paperWidth", printer.paperWidth.name)
                put("lastSeen", printer.lastSeen)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_DEVICE_PRINTERS, array.toString()).apply()
    }

    fun addDevicePrinter(nickname: String, ip: String, port: Int = 9100, paperWidth: PaperWidth = PaperWidth.WIDTH_80MM): DevicePrinter {
        val printers = getDevicePrinters().toMutableList()
        val printer = DevicePrinter(
            id = UUID.randomUUID().toString(),
            nickname = nickname,
            connectionType = ConnectionType.NETWORK,
            ip = ip,
            port = port,
            paperWidth = paperWidth
        )
        printers.add(printer)
        saveDevicePrinters(printers)
        return printer
    }

    fun removeDevicePrinter(id: String) {
        val printers = getDevicePrinters().filter { it.id != id }
        saveDevicePrinters(printers)
        // Also remove any role mappings for this printer
        val mappings = getRoleMappings().filter { it.printerId != id }
        saveRoleMappings(mappings)
    }

    fun getDevicePrinterById(id: String): DevicePrinter? {
        return getDevicePrinters().firstOrNull { it.id == id }
    }

    fun updateDevicePrinter(printer: DevicePrinter) {
        val printers = getDevicePrinters().map { 
            if (it.id == printer.id) printer else it 
        }
        saveDevicePrinters(printers)
    }

    fun togglePrinter(id: String, enabled: Boolean) {
        val printers = getDevicePrinters().map { 
            if (it.id == id) it.copy(isOnline = enabled) else it 
        }
        saveDevicePrinters(printers)
    }

    fun testConnection(ip: String, port: Int): Result<Boolean> {
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(ip, port), 3000)
            socket.close()
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==================== ROLE MAPPINGS (per restaurant/location) ====================

    fun getRoleMappings(): List<RoleMapping> {
        val json = prefs.getString(KEY_ROLE_MAPPINGS, "[]") ?: "[]"
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                val role = try { 
                    PrinterRole.valueOf(obj.getString("role")) 
                } catch (e: Exception) { 
                    PrinterRole.KITCHEN 
                }
                RoleMapping(
                    restaurantId = obj.getString("restaurantId"),
                    locationId = obj.optString("locationId", ""),
                    deviceId = obj.getString("deviceId"),
                    role = role,
                    printerId = obj.getString("printerId")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveRoleMappings(mappings: List<RoleMapping>) {
        val array = JSONArray()
        mappings.forEach { mapping ->
            val obj = JSONObject().apply {
                put("restaurantId", mapping.restaurantId)
                put("locationId", mapping.locationId)
                put("deviceId", mapping.deviceId)
                put("role", mapping.role.name)
                put("printerId", mapping.printerId)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_ROLE_MAPPINGS, array.toString()).apply()
    }

    fun setRoleMapping(restaurantId: String, locationId: String, role: PrinterRole, printerId: String) {
        val deviceId = getDeviceId()
        val mappings = getRoleMappings().toMutableList()
        
        // Remove existing mapping for this role/restaurant/location/device
        mappings.removeAll { 
            it.restaurantId == restaurantId && 
            it.locationId == locationId && 
            it.deviceId == deviceId && 
            it.role == role 
        }
        
        // Add new mapping if printerId is not empty
        if (printerId.isNotEmpty()) {
            mappings.add(RoleMapping(restaurantId, locationId, deviceId, role, printerId))
        }
        
        saveRoleMappings(mappings)
    }

    fun getRoleMappingsForCurrentContext(): List<RoleMapping> {
        val restaurantId = getCurrentRestaurantId()
        val locationId = getCurrentLocationId()
        val deviceId = getDeviceId()
        
        return getRoleMappings().filter {
            it.restaurantId == restaurantId &&
            it.locationId == locationId &&
            it.deviceId == deviceId
        }
    }

    fun getPrinterForRole(role: PrinterRole): DevicePrinter? {
        val mapping = getRoleMappingsForCurrentContext().firstOrNull { it.role == role }
        return if (mapping != null) getDevicePrinterById(mapping.printerId) else null
    }

    fun getDrawerPrinter(): DevicePrinter? {
        return getPrinterForRole(PrinterRole.DRAWER)
    }

    // ==================== RESTAURANTS ====================

    fun getRestaurants(): List<Restaurant> {
        val json = prefs.getString(KEY_RESTAURANTS, "[]") ?: "[]"
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                val locationsArray = obj.optJSONArray("locations") ?: JSONArray()
                val locations = (0 until locationsArray.length()).map { j ->
                    val locObj = locationsArray.getJSONObject(j)
                    Location(
                        id = locObj.getString("id"),
                        name = locObj.getString("name")
                    )
                }
                Restaurant(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    locations = locations
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveRestaurants(restaurants: List<Restaurant>) {
        val array = JSONArray()
        restaurants.forEach { restaurant ->
            val locationsArray = JSONArray()
            restaurant.locations.forEach { loc ->
                val locObj = JSONObject().apply {
                    put("id", loc.id)
                    put("name", loc.name)
                }
                locationsArray.put(locObj)
            }
            val obj = JSONObject().apply {
                put("id", restaurant.id)
                put("name", restaurant.name)
                put("locations", locationsArray)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_RESTAURANTS, array.toString()).apply()
    }

    // ==================== SYNC WITH WEB ====================

    fun syncFromServer(): Result<String> {
        return try {
            val baseUrl = getServerUrl()
            val deviceId = getDeviceId()
            val currentRestaurantId = getCurrentRestaurantId()
            
            // Fetch restaurants for this device - include restaurantId so server knows which printers to return
            val urlStr = if (currentRestaurantId.isNotEmpty()) {
                "$baseUrl/api/bridge/device/$deviceId/config?restaurantId=$currentRestaurantId"
            } else {
                "$baseUrl/api/bridge/device/$deviceId/config"
            }
            val url = java.net.URL(urlStr)
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")

            if (conn.responseCode == 200) {
                val reader = java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()
                conn.disconnect()

                val json = JSONObject(response)
                
                // Check pairing status first
                val isPaired = json.optBoolean("isPaired", false)
                val errorCode = json.optString("error", "")
                val errorMessage = json.optString("message", "")
                
                if (!isPaired) {
                    // Device not paired - save status and return error
                    setPairingStatus(
                        isPaired = false,
                        error = errorMessage.ifEmpty { "Device not paired. Ask admin to pair via web dashboard." }
                    )
                    return Result.failure(Exception("NOT_PAIRED: $errorMessage"))
                }
                
                // Device is paired - save pairing info
                val restaurantName = json.optString("restaurantName", "")
                val locationName = json.optString("locationName", "Default")
                val restaurantId = json.optString("restaurantId", "")
                val locationId = json.optString("locationId", "")
                
                setPairingStatus(
                    isPaired = true,
                    restaurantName = restaurantName,
                    locationName = locationName,
                    error = ""
                )
                
                // Store the paired restaurant/location IDs (read-only from server)
                if (restaurantId.isNotEmpty()) {
                    setCurrentRestaurantId(restaurantId)
                }
                if (locationId.isNotEmpty()) {
                    setCurrentLocationId(locationId)
                }
                
                // Parse restaurants
                val restaurantsArray = json.optJSONArray("restaurants")
                if (restaurantsArray != null) {
                    val restaurants = (0 until restaurantsArray.length()).map { i ->
                        val obj = restaurantsArray.getJSONObject(i)
                        val locationsArray = obj.optJSONArray("locations") ?: JSONArray()
                        val locations = (0 until locationsArray.length()).map { j ->
                            val locObj = locationsArray.getJSONObject(j)
                            Location(locObj.getString("id"), locObj.getString("name"))
                        }
                        Restaurant(obj.getString("id"), obj.getString("name"), locations)
                    }
                    saveRestaurants(restaurants)
                }
                
                // Parse printers from server (save locally BEFORE processing role mappings)
                val printersArray = json.optJSONArray("printers")
                var syncedPrinters = 0
                if (printersArray != null && printersArray.length() > 0) {
                    for (i in 0 until printersArray.length()) {
                        val obj = printersArray.getJSONObject(i)
                        val printerId = obj.getString("id")
                        val nickname = obj.optString("nickname", "Printer ${i + 1}")
                        val ip = obj.optString("ip", "")
                        val port = obj.optInt("port", 9100)
                        val paperWidth = try { 
                            PaperWidth.valueOf(obj.optString("paperWidth", "WIDTH_80MM")) 
                        } catch (e: Exception) { 
                            PaperWidth.WIDTH_80MM 
                        }
                        
                        if (ip.isNotEmpty()) {
                            // Check if printer already exists
                            val existingPrinters = getDevicePrinters()
                            val exists = existingPrinters.any { it.id == printerId || (it.ip == ip && it.port == port) }
                            
                            if (!exists) {
                                // Add new printer from server
                                val printer = DevicePrinter(
                                    id = printerId,
                                    nickname = nickname,
                                    connectionType = ConnectionType.NETWORK,
                                    ip = ip,
                                    port = port,
                                    paperWidth = paperWidth,
                                    isOnline = false,
                                    lastSeen = 0
                                )
                                val updatedList = existingPrinters + printer
                                saveDevicePrinters(updatedList)
                                syncedPrinters++
                            }
                        }
                    }
                }
                
                // Parse role mappings (only apply if printer exists locally)
                val mappingsArray = json.optJSONArray("roleMappings")
                if (mappingsArray != null) {
                    val localPrinterIds = getDevicePrinters().map { it.id }.toSet()
                    val validMappings = mutableListOf<RoleMapping>()
                    var skipped = 0
                    
                    for (i in 0 until mappingsArray.length()) {
                        val obj = mappingsArray.getJSONObject(i)
                        val printerId = obj.getString("printerId")
                        if (localPrinterIds.contains(printerId)) {
                            val role = try { PrinterRole.valueOf(obj.getString("role")) } catch (e: Exception) { continue }
                            validMappings.add(RoleMapping(
                                restaurantId = obj.getString("restaurantId"),
                                locationId = obj.optString("locationId", ""),
                                deviceId = deviceId,
                                role = role,
                                printerId = printerId
                            ))
                        } else {
                            skipped++
                        }
                    }
                    saveRoleMappings(validMappings)
                    
                    if (skipped > 0) {
                        return Result.success("Synced $syncedPrinters printer(s)! $skipped mapping(s) skipped - printer not found on device")
                    }
                }
                
                Result.success("Synced $syncedPrinters printer(s) and role mappings from server")
            } else {
                conn.disconnect()
                Result.failure(Exception("Server returned ${conn.responseCode}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun syncToServer(): Result<SyncResult> {
        return try {
            val baseUrl = getServerUrl()
            val deviceId = getDeviceId()
            val currentRestaurantId = getCurrentRestaurantId()
            val currentLocationId = getCurrentLocationId()
            val printers = getDevicePrinters()
            val mappings = getRoleMappings()
            
            // Require restaurant to be selected
            if (currentRestaurantId.isEmpty()) {
                return Result.failure(Exception("No restaurant selected. Please select a restaurant first."))
            }
            
            val url = java.net.URL("$baseUrl/api/bridge/device/$deviceId/sync")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            
            val printersArray = JSONArray()
            printers.forEach { printer ->
                val obj = JSONObject().apply {
                    put("id", printer.id)
                    put("nickname", printer.nickname)
                    put("connectionType", printer.connectionType.name)
                    put("ip", printer.ip)
                    put("port", printer.port)
                    put("paperWidth", printer.paperWidth.name)
                }
                printersArray.put(obj)
            }
            
            val mappingsArray = JSONArray()
            mappings.forEach { mapping ->
                val obj = JSONObject().apply {
                    put("restaurantId", mapping.restaurantId)
                    put("locationId", mapping.locationId)
                    put("deviceId", mapping.deviceId)
                    put("role", mapping.role.name)
                    put("printerId", mapping.printerId)
                }
                mappingsArray.put(obj)
            }
            
            val requestBody = JSONObject().apply {
                put("deviceId", deviceId)
                put("restaurantId", currentRestaurantId)
                put("locationId", currentLocationId)
                put("printers", printersArray)
                put("roleMappings", mappingsArray)
            }
            
            val writer = java.io.OutputStreamWriter(conn.outputStream)
            writer.write(requestBody.toString())
            writer.flush()
            writer.close()
            
            if (conn.responseCode == 200) {
                val reader = java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()
                conn.disconnect()
                
                val responseObj = JSONObject(response)
                Result.success(SyncResult(
                    created = responseObj.optInt("created", 0),
                    skipped = responseObj.optInt("skipped", 0),
                    message = responseObj.optString("message", "Synced")
                ))
            } else {
                conn.disconnect()
                Result.failure(Exception("Server returned ${conn.responseCode}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==================== LEGACY COMPATIBILITY ====================
    // These methods support the existing PrintService until it's fully migrated

    fun getRestaurantId(): String {
        return getCurrentRestaurantId()
    }

    fun setRestaurantId(id: String) {
        setCurrentRestaurantId(id)
    }

    // Legacy getPrinters - maps device printers to old format for PrintService
    data class Printer(
        val id: String,
        val name: String,
        val ip: String,
        val port: Int = 9100,
        val isEnabled: Boolean = true,
        val roles: Set<PrinterRole> = setOf(PrinterRole.KITCHEN, PrinterRole.BILL),
        val paperWidth: PaperWidth = PaperWidth.WIDTH_80MM,
        val isDrawerPrinter: Boolean = false,
        val copies: Int = 1,
        val fontSize: Int = 1,
        val isOnline: Boolean = false,
        val lastSeen: Long = 0
    )

    fun getPrinters(): List<Printer> {
        val devicePrinters = getDevicePrinters()
        val mappings = getRoleMappingsForCurrentContext()
        
        return devicePrinters.map { dp ->
            val printerMappings = mappings.filter { it.printerId == dp.id }
            val roles = printerMappings.map { it.role }.toSet()
            val isDrawer = roles.contains(PrinterRole.DRAWER)
            
            Printer(
                id = dp.id,
                name = dp.nickname,
                ip = dp.ip,
                port = dp.port,
                isEnabled = true,
                roles = if (roles.isEmpty()) setOf(PrinterRole.KITCHEN, PrinterRole.BILL) else roles,
                paperWidth = dp.paperWidth,
                isDrawerPrinter = isDrawer,
                isOnline = dp.isOnline,
                lastSeen = dp.lastSeen
            )
        }
    }

    fun getPrintersForRole(role: PrinterRole): List<Printer> {
        return getPrinters().filter { it.roles.contains(role) }
    }

    fun syncPrintersFromServer(): Result<List<Printer>> {
        val result = syncFromServer()
        return if (result.isSuccess) {
            Result.success(getPrinters())
        } else {
            Result.failure(result.exceptionOrNull() ?: Exception("Sync failed"))
        }
    }

    fun syncPrintersToServer(): Result<SyncResult> {
        return syncToServer()
    }

    // ==================== SETTINGS ====================

    fun isAutoPrintEnabled(): Boolean {
        return prefs.getBoolean(KEY_AUTO_PRINT, true)
    }

    fun setAutoPrintEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_PRINT, enabled).apply()
    }

    fun getPollInterval(): Long {
        return prefs.getLong(KEY_POLL_INTERVAL, 2000)
    }

    fun setPollInterval(intervalMs: Long) {
        prefs.edit().putLong(KEY_POLL_INTERVAL, intervalMs).apply()
    }

    fun getLastOrderId(): String? {
        return prefs.getString(KEY_LAST_ORDER_ID, null)
    }

    fun setLastOrderId(orderId: String) {
        prefs.edit().putString(KEY_LAST_ORDER_ID, orderId).apply()
    }
    
    fun isVibrationEnabled(): Boolean {
        return prefs.getBoolean(KEY_VIBRATION_ENABLED, true)
    }
    
    fun setVibrationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VIBRATION_ENABLED, enabled).apply()
    }
    
    fun vibrate() {
        if (!isVibrationEnabled()) return
        try {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(300)
                }
            }
        } catch (e: Exception) { /* ignore */ }
    }
    
    // Kitchen Sound (beep) - separate from TTS
    fun isKitchenSoundEnabled(): Boolean {
        return prefs.getBoolean(KEY_KITCHEN_SOUND_ENABLED, true)
    }
    
    fun setKitchenSoundEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KITCHEN_SOUND_ENABLED, enabled).apply()
    }
    
    // Kitchen TTS (voice)
    fun isKitchenTtsEnabled(): Boolean {
        return prefs.getBoolean(KEY_KITCHEN_TTS_ENABLED, true)
    }
    
    fun setKitchenTtsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KITCHEN_TTS_ENABLED, enabled).apply()
    }
    
    fun isAutoDrawerOnCash(): Boolean {
        return prefs.getBoolean(KEY_AUTO_DRAWER_CASH, true)
    }
    
    fun setAutoDrawerOnCash(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_DRAWER_CASH, enabled).apply()
    }
    
    fun getKotCopies(): Int {
        return prefs.getInt(KEY_KOT_COPIES, 1)
    }
    
    fun setKotCopies(copies: Int) {
        prefs.edit().putInt(KEY_KOT_COPIES, copies.coerceIn(1, 5)).apply()
    }
    
    fun getBillCopies(): Int {
        return prefs.getInt(KEY_BILL_COPIES, 1)
    }
    
    fun setBillCopies(copies: Int) {
        prefs.edit().putInt(KEY_BILL_COPIES, copies.coerceIn(1, 5)).apply()
    }
    
    fun getGlobalFontSize(): Int {
        return prefs.getInt(KEY_GLOBAL_FONT_SIZE, 1)
    }
    
    fun setGlobalFontSize(size: Int) {
        prefs.edit().putInt(KEY_GLOBAL_FONT_SIZE, size.coerceIn(1, 2)).apply()
    }

    // ==================== CONNECTION TESTING ====================

    fun testConnection(ip: String, port: Int, timeoutMs: Int = 5000): Result<Boolean> {
        var lastException: Exception? = null
        repeat(3) { attempt ->
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                socket.close()
                return Result.success(true)
            } catch (e: Exception) {
                lastException = e
                if (attempt < 2) {
                    Thread.sleep(500)
                }
            }
        }
        return Result.failure(lastException ?: Exception("Connection failed"))
    }

    fun updatePrinterStatus(printerId: String, isOnline: Boolean) {
        printerStatus[printerId] = isOnline
        if (isOnline) {
            val printers = getDevicePrinters().map { 
                if (it.id == printerId) it.copy(lastSeen = System.currentTimeMillis()) else it 
            }
            saveDevicePrinters(printers)
        }
    }
    
    fun checkPrinterStatus(printer: DevicePrinter): Boolean {
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(printer.ip, printer.port), 2000)
            socket.close()
            updatePrinterStatus(printer.id, true)
            true
        } catch (e: Exception) {
            updatePrinterStatus(printer.id, false)
            false
        }
    }
    
    fun checkAllPrinterStatus() {
        getDevicePrinters().forEach { checkPrinterStatus(it) }
    }
}
