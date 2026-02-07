package ai.restorank.bridge

import ai.restorank.restorankai2pos.R
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class KdsActivity : AppCompatActivity() {
    
    private lateinit var printerManager: PrinterManager
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    
    private lateinit var ordersRecycler: RecyclerView
    private lateinit var emptyState: View
    private lateinit var onlineIndicator: View
    private lateinit var txtOrderCount: TextView
    
    private val orders = mutableListOf<KdsOrder>()
    private var selectedOrderId: String? = null
    private var currentFilter = "all"
    private var isPolling = false
    
    data class KdsOrder(
        val id: String,
        val orderId: String,
        val tableName: String,
        val orderType: String,
        val status: String,
        val items: List<KdsItem>,
        val createdAt: Long
    )
    
    data class KdsItem(
        val name: String,
        val quantity: Int,
        val notes: String?
    )
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_kds)
        
        printerManager = PrinterManager(this)
        
        initViews()
        setupClickListeners()
        setupRecyclerView()
        startPolling()
        startBreathingAnimation()
    }
    
    private fun initViews() {
        ordersRecycler = findViewById(R.id.ordersRecycler)
        emptyState = findViewById(R.id.emptyState)
        onlineIndicator = findViewById(R.id.onlineIndicator)
        txtOrderCount = findViewById(R.id.txtOrderCount)
    }
    
    private fun setupClickListeners() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        
        findViewById<TextView>(R.id.tabAll).setOnClickListener { setFilter("all") }
        findViewById<TextView>(R.id.tabNew).setOnClickListener { setFilter("new") }
        findViewById<TextView>(R.id.tabPreparing).setOnClickListener { setFilter("preparing") }
        findViewById<TextView>(R.id.tabReady).setOnClickListener { setFilter("ready") }
        
        findViewById<Button>(R.id.btnBumpSelected).setOnClickListener { bumpSelected() }
        findViewById<Button>(R.id.btnRecall).setOnClickListener { recallLast() }
    }
    
    private fun setupRecyclerView() {
        ordersRecycler.layoutManager = GridLayoutManager(this, 2)
        ordersRecycler.adapter = OrdersAdapter()
    }
    
    private fun setFilter(filter: String) {
        currentFilter = filter
        updateFilterTabs()
        refreshDisplay()
    }
    
    private fun updateFilterTabs() {
        val tabs = listOf(
            R.id.tabAll to "all",
            R.id.tabNew to "new",
            R.id.tabPreparing to "preparing",
            R.id.tabReady to "ready"
        )
        
        tabs.forEach { (id, filter) ->
            val tab = findViewById<TextView>(id)
            if (filter == currentFilter) {
                tab.setBackgroundResource(R.drawable.tab_selected)
                tab.setTextColor(ContextCompat.getColor(this, R.color.text_dark))
            } else {
                tab.setBackgroundResource(R.drawable.tab_unselected)
                tab.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            }
        }
    }
    
    private fun startPolling() {
        isPolling = true
        pollOrders()
    }
    
    private fun pollOrders() {
        if (!isPolling) return
        
        executor.execute {
            try {
                val fetchedOrders = fetchOrders()
                handler.post {
                    orders.clear()
                    orders.addAll(fetchedOrders)
                    refreshDisplay()
                }
            } catch (e: Exception) {
                // Silently handle errors during polling
            }
            
            handler.postDelayed({ pollOrders() }, 5000)
        }
    }
    
    private fun fetchOrders(): List<KdsOrder> {
        val baseUrl = printerManager.getServerUrl()
        val restaurantId = printerManager.getRestaurantId()
        
        val url = URL("$baseUrl/api/restaurants/$restaurantId/orders?status=new,preparing,ready&limit=50")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        
        if (conn.responseCode == 200) {
            val reader = BufferedReader(InputStreamReader(conn.inputStream))
            val response = reader.readText()
            reader.close()
            conn.disconnect()
            
            val array = JSONArray(response)
            return (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                parseOrder(obj)
            }
        }
        conn.disconnect()
        return emptyList()
    }
    
    private fun parseOrder(json: JSONObject): KdsOrder {
        val itemsArray = json.optJSONArray("items") ?: JSONArray()
        val items = (0 until itemsArray.length()).map { i ->
            val item = itemsArray.getJSONObject(i)
            KdsItem(
                name = item.optString("name", "Item"),
                quantity = item.optInt("quantity", 1),
                notes = item.optString("instructions").takeIf { it.isNotEmpty() }
            )
        }
        
        return KdsOrder(
            id = json.optString("id"),
            orderId = json.optString("id").takeLast(6).uppercase(),
            tableName = json.optString("tableName", "").ifEmpty { 
                json.optString("type", "Order").replaceFirstChar { it.uppercase() }
            },
            orderType = json.optString("type", "dine-in"),
            status = json.optString("status", "new"),
            items = items,
            createdAt = try {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault())
                    .parse(json.optString("createdAt"))?.time ?: System.currentTimeMillis()
            } catch (e: Exception) {
                System.currentTimeMillis()
            }
        )
    }
    
    private fun refreshDisplay() {
        val filtered = when (currentFilter) {
            "new" -> orders.filter { it.status == "new" }
            "preparing" -> orders.filter { it.status == "preparing" }
            "ready" -> orders.filter { it.status == "ready" }
            else -> orders
        }
        
        txtOrderCount.text = "${filtered.size} Orders"
        emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        ordersRecycler.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        
        (ordersRecycler.adapter as? OrdersAdapter)?.updateOrders(filtered)
    }
    
    private fun bumpOrder(order: KdsOrder) {
        executor.execute {
            try {
                val baseUrl = printerManager.getServerUrl()
                val newStatus = when (order.status) {
                    "new" -> "preparing"
                    "preparing" -> "ready"
                    "ready" -> "served"
                    else -> return@execute
                }
                
                val url = URL("$baseUrl/api/orders/${order.id}/status")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "PATCH"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                
                val output = OutputStreamWriter(conn.outputStream)
                output.write("{\"status\": \"$newStatus\"}")
                output.flush()
                output.close()
                
                conn.responseCode
                conn.disconnect()
                
                handler.post {
                    Toast.makeText(this, "Order bumped to $newStatus", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                handler.post {
                    Toast.makeText(this, "Failed to bump order", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    
    private fun bumpSelected() {
        selectedOrderId?.let { id ->
            orders.find { it.id == id }?.let { bumpOrder(it) }
        } ?: Toast.makeText(this, "Select an order first", Toast.LENGTH_SHORT).show()
    }
    
    private fun recallLast() {
        Toast.makeText(this, "Recall feature coming soon", Toast.LENGTH_SHORT).show()
    }
    
    private fun startBreathingAnimation() {
        val scaleX = ObjectAnimator.ofFloat(onlineIndicator, "scaleX", 0.95f, 1.1f, 0.95f)
        val scaleY = ObjectAnimator.ofFloat(onlineIndicator, "scaleY", 0.95f, 1.1f, 0.95f)
        
        scaleX.duration = 2000
        scaleY.duration = 2000
        scaleX.repeatCount = ValueAnimator.INFINITE
        scaleY.repeatCount = ValueAnimator.INFINITE
        scaleX.interpolator = AccelerateDecelerateInterpolator()
        scaleY.interpolator = AccelerateDecelerateInterpolator()
        
        scaleX.start()
        scaleY.start()
    }
    
    private fun getElapsedTime(createdAt: Long): String {
        val elapsed = (System.currentTimeMillis() - createdAt) / 1000
        val minutes = elapsed / 60
        val seconds = elapsed % 60
        return String.format("%d:%02d", minutes, seconds)
    }
    
    private fun getStatusColor(status: String): Int {
        return when (status) {
            "new" -> ContextCompat.getColor(this, R.color.status_blue)
            "preparing" -> ContextCompat.getColor(this, R.color.status_yellow)
            "ready" -> ContextCompat.getColor(this, R.color.status_green)
            else -> ContextCompat.getColor(this, R.color.text_muted)
        }
    }
    
    inner class OrdersAdapter : RecyclerView.Adapter<OrdersAdapter.ViewHolder>() {
        
        private var displayOrders = listOf<KdsOrder>()
        
        fun updateOrders(newOrders: List<KdsOrder>) {
            displayOrders = newOrders
            notifyDataSetChanged()
        }
        
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_kds_order, parent, false)
            return ViewHolder(view)
        }
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(displayOrders[position])
        }
        
        override fun getItemCount() = displayOrders.size
        
        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val card: MaterialCardView = view.findViewById(R.id.orderCard)
            private val tableName: TextView = view.findViewById(R.id.txtTableName)
            private val orderId: TextView = view.findViewById(R.id.txtOrderId)
            private val timer: TextView = view.findViewById(R.id.txtTimer)
            private val statusBadge: TextView = view.findViewById(R.id.txtStatus)
            private val itemsContainer: LinearLayout = view.findViewById(R.id.itemsContainer)
            private val bumpButton: Button = view.findViewById(R.id.btnBump)
            
            fun bind(order: KdsOrder) {
                tableName.text = order.tableName
                orderId.text = "#${order.orderId}"
                timer.text = getElapsedTime(order.createdAt)
                statusBadge.text = order.status.uppercase()
                statusBadge.setBackgroundColor(getStatusColor(order.status))
                
                val isSelected = order.id == selectedOrderId
                val strokePx = (3 * resources.displayMetrics.density).toInt()
                card.strokeWidth = if (isSelected) strokePx else 0
                card.setStrokeColor(ContextCompat.getColorStateList(this@KdsActivity, R.color.accent_green))
                
                itemsContainer.removeAllViews()
                order.items.forEach { item ->
                    val itemView = TextView(this@KdsActivity).apply {
                        text = "${item.quantity}x ${item.name}"
                        setTextColor(ContextCompat.getColor(context, R.color.text_white))
                        textSize = 14f
                        setPadding(0, 4, 0, 4)
                    }
                    itemsContainer.addView(itemView)
                    
                    item.notes?.let { notes ->
                        val notesView = TextView(this@KdsActivity).apply {
                            text = "  → $notes"
                            setTextColor(ContextCompat.getColor(context, R.color.status_yellow))
                            textSize = 12f
                        }
                        itemsContainer.addView(notesView)
                    }
                }
                
                card.setOnClickListener {
                    selectedOrderId = if (selectedOrderId == order.id) null else order.id
                    notifyDataSetChanged()
                }
                
                bumpButton.setOnClickListener {
                    bumpOrder(order)
                }
                
                handler.postDelayed({
                    if (adapterPosition != RecyclerView.NO_POSITION) {
                        timer.text = getElapsedTime(order.createdAt)
                    }
                }, 1000)
            }
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        isPolling = false
        executor.shutdown()
    }
}
