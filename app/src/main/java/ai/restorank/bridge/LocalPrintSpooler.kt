package ai.restorank.bridge

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue

class LocalPrintSpooler(private val context: Context) {
    
    companion object {
        private const val TAG = "LocalPrintSpooler"
        private const val PREFS_NAME = "print_spooler_prefs"
        private const val KEY_OFFLINE_QUEUE = "offline_queue"
        private const val MAX_OFFLINE_JOBS = 100
    }
    
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val pendingQueue = ConcurrentLinkedQueue<PrintJob>()
    private val failedQueue = ConcurrentLinkedQueue<PrintJob>()
    
    data class PrintJob(
        val id: String,
        val orderId: String,
        val type: String,
        val printerIp: String,
        val printerPort: Int,
        val data: ByteArray,
        val createdAt: Long,
        var retryCount: Int = 0,
        var lastError: String? = null
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("id", id)
                put("orderId", orderId)
                put("type", type)
                put("printerIp", printerIp)
                put("printerPort", printerPort)
                put("data", Base64.getEncoder().encodeToString(data))
                put("createdAt", createdAt)
                put("retryCount", retryCount)
                put("lastError", lastError ?: "")
            }
        }
        
        companion object {
            fun fromJson(json: JSONObject): PrintJob {
                return PrintJob(
                    id = json.optString("id"),
                    orderId = json.optString("orderId"),
                    type = json.optString("type"),
                    printerIp = json.optString("printerIp"),
                    printerPort = json.optInt("printerPort", 9100),
                    data = Base64.getDecoder().decode(json.optString("data", "")),
                    createdAt = json.optLong("createdAt"),
                    retryCount = json.optInt("retryCount", 0),
                    lastError = json.optString("lastError").takeIf { it.isNotEmpty() }
                )
            }
        }
    }
    
    init {
        loadOfflineQueue()
    }
    
    fun addJob(job: PrintJob) {
        pendingQueue.add(job)
        Log.d(TAG, "Job added to spooler: ${job.id}")
    }
    
    fun getNextJob(): PrintJob? {
        return pendingQueue.poll()
    }
    
    fun requeueJob(job: PrintJob, error: String) {
        job.retryCount++
        job.lastError = error
        
        if (job.retryCount < 3) {
            pendingQueue.add(job)
            Log.d(TAG, "Job requeued (attempt ${job.retryCount}): ${job.id}")
        } else {
            failedQueue.add(job)
            saveOfflineQueue()
            Log.w(TAG, "Job moved to failed queue after ${job.retryCount} attempts: ${job.id}")
        }
    }
    
    fun saveToOfflineStorage(job: PrintJob) {
        failedQueue.add(job)
        saveOfflineQueue()
        Log.d(TAG, "Job saved to offline storage: ${job.id}")
    }
    
    fun getPendingCount(): Int = pendingQueue.size
    
    fun getOfflineCount(): Int = failedQueue.size
    
    fun getOfflineJobs(): List<PrintJob> = failedQueue.toList()
    
    fun flushOfflineQueue(): List<PrintJob> {
        val jobs = failedQueue.toList()
        jobs.forEach { job ->
            job.retryCount = 0
            pendingQueue.add(job)
        }
        failedQueue.clear()
        saveOfflineQueue()
        Log.d(TAG, "Flushed ${jobs.size} jobs from offline queue")
        return jobs
    }
    
    fun clearOfflineQueue() {
        failedQueue.clear()
        saveOfflineQueue()
        Log.d(TAG, "Cleared offline queue")
    }
    
    private fun saveOfflineQueue() {
        try {
            val jsonArray = JSONArray()
            failedQueue.take(MAX_OFFLINE_JOBS).forEach { job ->
                jsonArray.put(job.toJson())
            }
            prefs.edit().putString(KEY_OFFLINE_QUEUE, jsonArray.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save offline queue: ${e.message}")
        }
    }
    
    private fun loadOfflineQueue() {
        try {
            val jsonStr = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
            val jsonArray = JSONArray(jsonStr)
            for (i in 0 until jsonArray.length()) {
                val job = PrintJob.fromJson(jsonArray.getJSONObject(i))
                failedQueue.add(job)
            }
            Log.d(TAG, "Loaded ${failedQueue.size} jobs from offline storage")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load offline queue: ${e.message}")
        }
    }
    
    fun getStatus(): SpoolerStatus {
        return SpoolerStatus(
            isActive = true,
            pendingJobs = pendingQueue.size,
            offlineJobs = failedQueue.size,
            lastActivity = System.currentTimeMillis()
        )
    }
    
    data class SpoolerStatus(
        val isActive: Boolean,
        val pendingJobs: Int,
        val offlineJobs: Int,
        val lastActivity: Long
    )
}
