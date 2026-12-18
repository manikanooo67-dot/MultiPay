package com.example.multipay

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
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

class MainActivity : Activity() {

    private val webs = mutableListOf<WebView>()
    private lateinit var grid: LinearLayout
    private lateinit var pageUrl: EditText
    private lateinit var countBox: EditText
    private lateinit var codeBox: EditText
    private lateinit var statusTxt: TextView
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    @Volatile private var server: ServerSocket? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastWindow = 0
    private var received = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111111"))
        }
        val gear = icon("⚙")
        val reload = icon("↻")
        statusTxt = TextView(this).apply {
            text = "جاهز"
            setTextColor(Color.parseColor("#4CAF50"))
            textSize = 12f
            setPadding(10, 0, 10, 0)
        }
        bar.addView(gear); bar.addView(reload)
        bar.addView(statusTxt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)

        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        pageUrl = EditText(this).apply {
            hint = "رابط صفحة الشحن"
            setSingleLine()
            setText(prefs.getString("page", ""))
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        countBox = EditText(this).apply {
            hint = "عدد النوافذ (1-8)"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("n", 4).toString())
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val apply = Button(this).apply {
            text = "تطبيق وتحميل"
            setOnClickListener { applySettings() }
        }
        val clear = Button(this).apply {
            text = "مسح الكل"
            setOnClickListener { loadAll() }
        }

        val sizePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sizePanel.addView(slider("العرض", "wp", 100))
        sizePanel.addView(slider("الارتفاع", "hp", 100))

        val settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(20, 10, 20, 10)
            addView(sizePanel)
            addView(pageUrl); addView(countBox)
            addView(apply); addView(clear)
        }
        root.addView(settingsPanel)

        codeBox = EditText(this).apply {
            hint = "أكواد يدوية (مفصولة بمسافة أو سطر)"
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val run = Button(this).apply {
            text = "نفّذ"
            setOnClickListener {
                val codes = codeBox.text.toString().split(Regex("[\\s,;]+")).filter { it.length >= 6 }
                if (codes.isNotEmpty()) {
                    received += codes.size
                    updateStatus()
                    dispatch(codes)
                }
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(codeBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f))
        row.addView(run, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)

        setContentView(root)

        gear.setOnClickListener {
            settingsPanel.visibility =
                if (settingsPanel.visibility == View.GONE) View.VISIBLE else View.GONE
        }
        reload.setOnClickListener { loadAll() }

        buildGrid(prefs.getInt("n", 4))
        loadAll()
        startServer()
    }

    private fun updateStatus() {
        mainHandler.post {
            statusTxt.text = "مستلم: $received"
        }
    }

    private fun icon(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 22f
        setPadding(30, 10, 30, 10)
    }

    private fun slider(label: String, key: String, def: Int): LinearLayout {
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setPadding(20, 10, 20, 0)
            text = "$label ${prefs.getInt(key, def)}%"
        }
        val sb = SeekBar(this).apply {
            max = 70
            progress = prefs.getInt(key, def) - 30
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    tv.text = "$label ${p + 30}%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs.edit().putInt(key, progress + 30).apply()
                    val w = resources.displayMetrics.widthPixels * (prefs.getInt("wp", 100)) / 100
                    val h = resources.displayMetrics.heightPixels * (prefs.getInt("hp", 100)) / 100
                    grid.layoutParams = LinearLayout.LayoutParams(w, h)
                    grid.requestLayout()
                }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv); addView(sb)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildGrid(n: Int) {
        webs.forEach { it.destroy() }
        webs.clear(); grid.removeAllViews()
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        var row: LinearLayout? = null
        for (k in 0 until n) {
            if (k % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(match, 0, 1f))
            }
            val web = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                // أقصى سرعة: منع الصور والـ CSS والخطوط
                settings.blockNetworkImage = true
                settings.loadsImagesAutomatically = false
                settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                settings.mediaPlaybackRequiresUserGesture = false
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                webViewClient = WebViewClient()
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            webs.add(web)
            row!!.addView(web, LinearLayout.LayoutParams(0, match, 1f).apply {
                setMargins(1, 1, 1, 1)
            })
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

    private fun startServer() {
        thread {
            try {
                val ss = ServerSocket(8765, 500, InetAddress.getByName("127.0.0.1"))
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
            s.soTimeout = 500
            val buf = ByteArray(4096)
            val inp = s.getInputStream()
            val r = inp.read(buf)
            if (r <= 0) return
            val text = String(buf, 0, r).trim()
            val firstLine = text.substringBefore("\r\n").substringBefore("\n")
            val raw = if (firstLine.startsWith("GET") || firstLine.startsWith("POST")) {
                firstLine.substringAfter("c=", "").substringBefore(" ")
            } else {
                firstLine
            }
            val codes = raw.split(',', ' ', ';', '\n')
                .map { it.trim() }
                .filter { it.length >= 6 && it.all(Char::isDigit) }
            if (codes.isNotEmpty()) {
                received += codes.size
                updateStatus()
                mainHandler.post { dispatch(codes) }
            }
            try {
                s.getOutputStream().write("ok".toByteArray())
                s.getOutputStream().flush()
            } catch (_: Exception) {}
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun dispatch(codes: List<String>) {
        val n = webs.size
        if (n == 0) return
        for (code in codes) {
            val idx = lastWindow % n
            webs[idx].evaluateJavascript(JS.replace("__CODE__", JSONObject.quote(code)), null)
            lastWindow = (idx + 1) % n
        }
    }

    override fun onDestroy() {
        try { server?.close() } catch (_: Exception) {}
        webs.forEach { it.destroy() }
        super.onDestroy()
    }

    companion object {
        private const val JS = """
        (function(code){
          function fill(el){
            try {
              var d = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');
              d.set.call(el, code);
              el.dispatchEvent(new Event('input',{bubbles:true}));
              el.dispatchEvent(new Event('change',{bubbles:true}));
              el.dispatchEvent(new KeyboardEvent('keyup',{bubbles:true}));
              return true;
            } catch(e){ return false; }
          }
          function findInput(doc){
            var inputs = Array.from(doc.querySelectorAll('input:not([type=hidden])'));
            var el = inputs.find(function(i){
              var s = (i.placeholder||'')+(i.name||'')+(i.id||'')+(i.getAttribute('aria-label')||'');
              return /كلمة مرور|password|pin|card|code|كود|رمز/i.test(s);
            });
            if(el) return el;
            return inputs.find(function(i){
              var t = (i.type||'text').toLowerCase();
              return (t==='text'||t==='tel'||t==='number'||t==='password') && i.offsetParent!==null;
            }) || inputs[0];
          }
          var tries = 0;
          var maxTries = 50; // 50 محاولة فقط (~200ms)
          (function go(){
            tries++;
            var docs = [document];
            try {
              for(var i=0;i<window.frames.length;i++){
                try{ if(window.frames[i].document) docs.push(window.frames[i].document); }catch(e){}
              }
            } catch(e){}
            var done = false;
            for(var j=0;j<docs.length && !done;j++){
              var inp = findInput(docs[j]);
              if(inp && !inp.disabled){
                fill(inp);
                var btns = Array.from(docs[j].querySelectorAll('button,[role=button],input[type=submit],a[role=button]'));
                var btn = btns.find(function(b){
                  var s = (b.innerText||b.value||b.getAttribute('aria-label')||'');
                  return /تأكيد|confirm|إرسال|send|متابعة|continue|next|تالي|login|دخول|submit/i.test(s);
                });
                if(btn && !btn.disabled){
                  btn.click();
                  done = true;
                }
              }
            }
            if(!done && tries < maxTries) setTimeout(go, 0); // 0ms بدون تأخير
          })();
        })(__CODE__);
        """
    }
}
