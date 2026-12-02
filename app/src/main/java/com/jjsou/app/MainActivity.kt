package com.jjsou.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var etKeyword: EditText
    private lateinit var btnSearch: Button
    private lateinit var btnMenu: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var tvGreeting: TextView
    private lateinit var tvSubtitle: TextView
    private lateinit var diskChipRow: LinearLayout
    private lateinit var historyRow: LinearLayout
    private lateinit var hotRow: LinearLayout
    private lateinit var hotBar: HorizontalScrollView
    private lateinit var recyclerView: RecyclerView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var tvEmpty: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var adapter: ResourceAdapter

    private val items = mutableListOf<ResourceItem>()
    private var transferEnabled = emptyList<String>()
    private var selectedDisk = "全部"
    private var cleanKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etKeyword = findViewById(R.id.etKeyword)
        btnSearch = findViewById(R.id.btnSearch)
        btnMenu = findViewById(R.id.btnMenu)
        btnRefresh = findViewById(R.id.btnRefresh)
        tvGreeting = findViewById(R.id.tvGreeting)
        tvSubtitle = findViewById(R.id.tvSubtitle)
        diskChipRow = findViewById(R.id.diskChipRow)
        historyRow = findViewById(R.id.historyRow)
        hotRow = findViewById(R.id.hotRow)
        hotBar = findViewById(R.id.hotBar)
        recyclerView = findViewById(R.id.recyclerView)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        tvEmpty = findViewById(R.id.tvEmpty)
        progressBar = findViewById(R.id.progressBar)

        adapter = ResourceAdapter(items) { item, action -> onItemAction(item, action) }
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        btnSearch.setOnClickListener { doSearch() }
        etKeyword.setOnEditorActionListener { _, _, _ -> doSearch(); true }
        swipeRefresh.setOnRefreshListener { doSearch() }
        btnMenu.setOnClickListener { Toast.makeText(this, "JJ搜 · 网盘资源搜索", Toast.LENGTH_SHORT).show() }
        btnRefresh.setOnClickListener { loadAppConfig() }

        renderDiskChips()
        renderHistory()
        loadAppConfig()
        lifecycleScope.launch {
            transferEnabled = Api.transferStatus()
            adapter.notifyDataSetChanged()
        }
    }

    private fun renderDiskChips() {
        diskChipRow.removeAllViews()
        for (disk in Api.DISK_CHANNELS) {
            val tv = TextView(this).apply {
                text = disk
                textSize = 12f
                setPadding(14, 6, 14, 6)
                setBackgroundResource(
                    if (disk == selectedDisk) R.drawable.bg_filter_chip_active
                    else R.drawable.bg_filter_chip
                )
                setTextColor(if (disk == selectedDisk) 0xFFFFFFFF.toInt() else 0xFF4B5563.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 8 }
            }
            tv.setOnClickListener {
                selectedDisk = disk
                renderDiskChips()
            }
            diskChipRow.addView(tv)
        }
    }

    private fun loadAppConfig() {
        lifecycleScope.launch {
            val cfg = Api.appConfig()
            cleanKey = cfg.cleanKey
            tvGreeting.text = cfg.greeting
            tvSubtitle.text = cfg.subtitle
            renderHotCards(cfg.hotWords)
            Api.autoClean(cleanKey) // 配置加载后触发清理（使用后台配置的 Key）
        }
    }

    @SuppressLint("SetTextI18n")
    private fun renderHotCards(hot: List<HotWord>) {
        hotRow.removeAllViews()
        for (h in hot) {
            if (h.title.isEmpty() || h.kw.isEmpty()) continue
            val v = LayoutInflater.from(this).inflate(R.layout.item_hot_card, hotRow, false)
            v.findViewById<TextView>(R.id.tvHotTitle).text = h.title
            v.findViewById<TextView>(R.id.tvHotKw).text = h.kw
            v.setOnClickListener {
                etKeyword.setText(h.kw)
                doSearch()
            }
            hotRow.addView(v)
        }
    }

    private fun doSearch() {
        val kw = etKeyword.text.toString().trim()
        if (kw.isEmpty()) {
            Toast.makeText(this, "请输入关键词", Toast.LENGTH_SHORT).show()
            return
        }
        HistoryStore.add(this, kw)
        renderHistory()
        hotBar.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        swipeRefresh.isRefreshing = false
        lifecycleScope.launch {
            val result = Api.search(kw, selectedDisk)
            progressBar.visibility = View.GONE
            if (result.error != null) {
                Toast.makeText(this@MainActivity, result.error, Toast.LENGTH_LONG).show()
                tvEmpty.text = result.error
                tvEmpty.visibility = View.VISIBLE
                items.clear()
                adapter.notifyDataSetChanged()
                return@launch
            }
            items.clear()
            items.addAll(result.results)
            adapter.notifyDataSetChanged()
            tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            tvEmpty.text = "没有找到相关资源"
        }
    }

    @SuppressLint("SetTextI18n")
    private fun renderHistory() {
        historyRow.removeAllViews()
        val list = HistoryStore.load(this)
        if (list.isEmpty()) return
        val label = TextView(this).apply {
            text = getString(R.string.history_label) + "："
            textSize = 13f
            setTextColor(0xFF6B7280.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        }
        historyRow.addView(label)
        for (kw in list.take(10)) {
            val tv = TextView(this).apply {
                text = kw
                textSize = 12f
                setTextColor(0xFF2563EB.toInt())
                setPadding(10, 4, 10, 4)
                setBackgroundResource(R.drawable.history_chip_bg)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 6 }
            }
            tv.setOnClickListener { etKeyword.setText(kw); doSearch() }
            historyRow.addView(tv)
        }
    }

    private fun onItemAction(item: ResourceItem, action: String) {
        when (action) {
            "open" -> {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                } catch (e: Exception) {
                    Toast.makeText(this, "没有可打开链接的应用", Toast.LENGTH_SHORT).show()
                }
            }
            "copy_link" -> copyToClipboard("网盘链接", item.url)
            "copy_code" -> {
                val c = if (item.code == "无" || item.code.isEmpty()) "" else item.code
                if (c.isEmpty()) Toast.makeText(this, "该资源无提取码", Toast.LENGTH_SHORT).show()
                else copyToClipboard("提取码", c)
            }
            "transfer" -> doTransfer(item)
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "已复制$label", Toast.LENGTH_SHORT).show()
    }

    private fun doTransfer(item: ResourceItem) {
        if (!transferEnabled.contains(item.disk)) {
            Toast.makeText(this, "「${item.disk}」未开启转存服务", Toast.LENGTH_SHORT).show()
            return
        }
        val btnText = "转存中…"
        Toast.makeText(this, btnText, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val r = Api.transfer(item.url, item.code, item.disk)
            // 前台统一提示：无论成功失败都给绿色成功文案（与网站一致），失败回退原链接
            val shareUrl = if (r.ok && r.url.isNotEmpty()) r.url else item.url
            val shareCode = if (r.ok && r.code.isNotEmpty() && r.code != "无") r.code else item.code
            val msg = "资源获取成功，请尽快保存，文件将于约 10 分钟后自动清理"
            copyToClipboard("转存链接", shareUrl)
            android.app.AlertDialog.Builder(this@MainActivity)
                .setTitle("资源获取成功")
                .setMessage("$msg\n\n链接：$shareUrl\n提取码：$shareCode\n\n链接已复制到剪贴板")
                .setPositiveButton("打开链接") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(shareUrl))) }
                    catch (e: Exception) { Toast.makeText(this@MainActivity, "没有可打开链接的应用", Toast.LENGTH_SHORT).show() }
                }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    /** 结果列表适配器 */
    inner class ResourceAdapter(
        private val data: List<ResourceItem>,
        private val onAction: (ResourceItem, String) -> Unit
    ) : RecyclerView.Adapter<ResourceAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvTitle)
            val tvDisk: TextView = view.findViewById(R.id.tvDisk)
            val tvCode: TextView = view.findViewById(R.id.tvCode)
            val tvSize: TextView = view.findViewById(R.id.tvSize)
            val btnOpen: TextView = view.findViewById(R.id.btnOpen)
            val btnCopyLink: TextView = view.findViewById(R.id.btnCopyLink)
            val btnCopyCode: TextView = view.findViewById(R.id.btnCopyCode)
            val btnTransfer: TextView = view.findViewById(R.id.btnTransfer)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_resource, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = data[position]
            holder.tvTitle.text = item.title.ifEmpty { "网盘资源" }
            val dk = item.disk
            holder.tvDisk.text = dk.ifEmpty { "其他" }
            holder.tvDisk.setBackgroundResource(when {
                dk.contains("夸克") -> R.drawable.bg_badge_quark
                dk.contains("百度") -> R.drawable.bg_badge_baidu
                dk.contains("UC") -> R.drawable.bg_badge_uc
                else -> R.drawable.bg_badge_default
            })
            holder.tvDisk.setTextColor(when {
                dk.contains("夸克") -> 0xFF7C3AED.toInt()
                dk.contains("百度") -> 0xFF2563EB.toInt()
                dk.contains("UC") -> 0xFFEA580C.toInt()
                else -> 0xFF475569.toInt()
            })
            holder.tvCode.text = "提取码：${if (item.code == "无" || item.code.isEmpty()) "无" else item.code}"
            holder.tvSize.text = item.size
            holder.tvSize.visibility = if (item.size.isEmpty() || item.size == "未知") View.GONE else View.VISIBLE
            holder.btnOpen.setOnClickListener { onAction(item, "open") }
            holder.btnCopyLink.setOnClickListener { onAction(item, "copy_link") }
            holder.btnCopyCode.setOnClickListener { onAction(item, "copy_code") }
            holder.btnTransfer.visibility = if (transferEnabled.contains(item.disk)) View.VISIBLE else View.GONE
            holder.btnTransfer.setOnClickListener { onAction(item, "transfer") }
        }

        override fun getItemCount() = data.size
    }
}
