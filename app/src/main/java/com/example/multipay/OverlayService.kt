package com.example.multipay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var ctx: Context
    private lateinit var panel: LinearLayout
    private lateinit var grid: LinearLayout
    private lateinit var lp: WindowManager.LayoutParams
    private val webs = mutableListOf<WebView>()
    private lateinit var pageUrl: EditText
    private lateinit var countBox: EditText
    private lateinit var codeBox: EditText
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var server: ServerSocket? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        buildWindow()
        startServer()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ov", "MultiPay", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "ov")
            .setContentTitle("MultiPay").setContentText("النافذة العائمة تعمل")
            .setSmallIcon(android.R.drawable.ic_menu_view).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, 0x40000000) else startForeground(1, n)
    }

    // ---------- النافذة ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun buildWindow() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ctx = ContextThemeWrapper(this, android.R.style.Theme_Material_Light)
        val dm = resources.displayMetrics
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun w(f: Float) = LinearLayout.LayoutParams(0, wrap, f)
        fun icon(t: String) = TextView(ctx).apply { text = t; setTextColor(Color.WHITE); textSize = 20f; setPadding(30, 10, 30, 10) }

        panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }

        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val gear = icon("⚙"); val size = icon("⤡"); val reload = icon("↻"); val close = icon("✕")
        val drag = TextView(ctx).apply {
            text = "• • •"; setTextColor(Color.WHITE); textSize = 20f
            gravity = Gravity.CENTER; setPadding(0, 10, 0, 10)
        }
        bar.addView(gear); bar.addView(size); bar.addView(reload)
        bar.addView(drag, w(1f)); bar.addView(close)
        panel.addView(bar, LinearLayout.LayoutParams(match, wrap))

        grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(grid, LinearLayout.LayoutParams(match, 0, 1f))

        pageUrl = EditText(ctx).apply {
            hint = "رابط صفحة الشحن"; setSingleLine(); setText(prefs.getString("page", ""))
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        countBox = EditText(ctx).apply {
            hint = "عدد النوافذ"; setSingleLine(); inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("n", 4).toString()); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val apply = Button(ctx).apply { text = "تطبيق وتحميل"; setOnClickListener { applySettings() } }
        fun slider(label: String, key: String, def: Int, onChange: (Int) -> Unit): LinearLayout {
            val tv = TextView(ctx).apply {
                setTextColor(Color.WHITE); setPadding(20, 10, 20, 0)
                text = "$label " + prefs.getInt(key, def) + "%"
            }
            val sb = SeekBar(ctx).apply {
                max = 70
                progress = prefs.getInt(key, def) - 30
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = p + 30
                        tv.text = "$label $v%"
                        if (fromUser) onChange(v)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {
                        prefs.edit().putInt(key, progress + 30).apply()
                    }
                })
            }
            return LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; addView(tv); addView(sb) }
        }
        val widthSlider = slider("العرض", "wp", 96) { v ->
            lp.width = dm.widthPixels * v / 100
            if (lp.x + lp.width > dm.widthPixels) lp.x = (dm.widthPixels - lp.width).coerceAtLeast(0)
            wm.updateViewLayout(panel, lp)
        }
        val heightSlider = slider("الارتفاع", "hp", 62) { v ->
            lp.height = dm.heightPixels * v / 100
            wm.updateViewLayout(panel, lp)
        }
        val settingsPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(widthSlider); addView(heightSlider)
            addView(pageUrl); addView(countBox); addView(apply)
        }
        panel.addView(settingsPanel, LinearLayout.LayoutParams(match, wrap))

        codeBox = EditText(ctx).apply {
            hint = "أكواد يدوية (مفصولة بمسافة)"; setSingleLine()
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val run = Button(ctx).apply {
            text = "نفّذ"
            setOnClickListener { dispatch(codeBox.text.toString().split(Regex("[\\s,;]+")).filter { it.length >= 8 }) }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(codeBox, w(3f)); row.addView(run, w(1f))
        panel.addView(row, LinearLayout.LayoutParams(match, wrap))

        lp = WindowManager.LayoutParams(
            dm.widthPixels * prefs.getInt("wp", 96) / 100, dm.heightPixels * prefs.getInt("hp", 62) / 100,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels * 0.02).toInt(); y = (dm.heightPixels * 0.12).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var rw = 0; var rh = 0
        drag.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    wm.updateViewLayout(panel, lp)
                }
            }
            true
        }
        size.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; rw = lp.width; rh = lp.height }
                MotionEvent.ACTION_MOVE -> {
                    lp.width = (rw + (e.rawX - sx).toInt()).coerceAtLeast(400)
                    lp.height = (rh + (e.rawY - sy).toInt()).coerceAtLeast(500)
                    wm.updateViewLayout(panel, lp)
                }
            }
            true
        }
        gear.setOnClickListener { settingsPanel.visibility = if (settingsPanel.visibility == View.GONE) View.VISIBLE else View.GONE }
        reload.setOnClickListener { loadAll() }
        close.setOnClickListener { stopSelf() }

        wm.addView(panel, lp)
        buildGrid(prefs.getInt("n", 4))
        loadAll()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildGrid(n: Int) {
        webs.forEach { it.destroy() }
        webs.clear(); grid.removeAllViews()
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        var row: LinearLayout? = null
        for (k in 0 until n) {
            if (k % 2 == 0) {
                row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(match, 0, 1f))
            }
            val web = WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        view?.tag = false
                    }
                    override fun onPageFinished(view: WebView?, url: String?) {
                        view?.evaluateJavascript(INIT_JS, null)
                        view?.tag = true
                    }
                }
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            webs.add(web)
            row!!.addView(web, LinearLayout.LayoutParams(0, match, 1f).apply { setMargins(1, 1, 1, 1) })
        }
    }

    private fun applySettings() {
        val n = (countBox.text.toString().toIntOrNull() ?: 4).coerceIn(1, 8)
        prefs.edit().putString("page", pageUrl.text.toString().trim()).putInt("n", n).apply()
        buildGrid(n)
        loadAll()
    }

    private fun loadAll() {
        val u = prefs.getString("page", "") ?: ""
        if (u.isNotBlank()) webs.forEach { it.loadUrl(u) }
    }

    // ---------- الاستلام من Termux ----------
    private fun startServer() {
        thread {
            try {
                val ss = ServerSocket(8765, 50, InetAddress.getByName("127.0.0.1"))
                server = ss
                while (!ss.isClosed) {
                    val s = ss.accept()
                    thread { handle(s) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun handle(s: Socket) {
        try {
            s.tcpNoDelay = true
            val line = s.getInputStream().bufferedReader().readLine() ?: return
            val q = line.substringAfter("c=", "").substringBefore(" ")
            val codes = q.split(',').filter { it.length >= 8 && it.all(Char::isDigit) }
            if (codes.isNotEmpty()) main.postAtFrontOfQueue { dispatch(codes) }   // أولاً: ننفّذ
            s.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                flush()
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    // ---------- التنفيذ: كل كود في نافذته ----------
    private fun dispatch(codes: List<String>) {
        val n = minOf(codes.size, webs.size)
        for (i in 0 until n) {
            val w = webs[i]
            val q = JSONObject.quote(codes[i])
            if (w.tag == true) w.evaluateJavascript("window.__go($q)", null)
            else w.evaluateJavascript(INIT_JS + "window.__go($q)", null)
        }
    }

    override fun onDestroy() {
        try { server?.close() } catch (_: Exception) {}
        webs.forEach { it.destroy() }
        if (::panel.isInitialized) wm.removeView(panel)
        super.onDestroy()
    }

    companion object {
        private const val INIT_JS = """
        (function(){
          if(window.__go) return;
          var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;
          var ch = new MessageChannel(), q = [];
          ch.port1.onmessage = function(){ var f = q.shift(); if(f) f(); };
          function tick(f){ q.push(f); ch.port2.postMessage(0); }
          var inp = null, btn = null;
          function findInput(){
            var l = document.querySelectorAll('input'), i;
            for(i=0;i<l.length;i++){ if(/كلمة مرور|password|pin|card/i.test(l[i].placeholder||'')) return l[i]; }
            return document.querySelector('input[type=text],input[type=password],input:not([type])');
          }
          function findBtn(){
            var l = document.querySelectorAll('button,[role=button],input[type=submit]'), i;
            for(i=0;i<l.length;i++){ if(/تأكيد|confirm/i.test(l[i].innerText||l[i].value||'')) return l[i]; }
            return null;
          }
          window.__go = function(code){
            if(!inp || !inp.isConnected) inp = findInput();
            if(!inp) return;
            setter.call(inp, code);
            inp.dispatchEvent(new Event('input',{bubbles:true}));
            inp.dispatchEvent(new Event('change',{bubbles:true}));
            var tries = 0;
            function step(){
              if(!btn || !btn.isConnected) btn = findBtn();
              if(btn && !btn.disabled){ btn.click(); return; }
              if(++tries < 3000) tick(step);
            }
            Promise.resolve().then(step);
          };
        })();
        """
    }
}
