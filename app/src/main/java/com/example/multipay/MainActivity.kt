package com.example.multipay

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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

class MainActivity : Activity() {

    private val webs = mutableListOf<WebView>()
    private lateinit var grid: LinearLayout
    private lateinit var pageUrl: EditText
    private lateinit var countBox: EditText
    private lateinit var codeBox: EditText
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    @Volatile private var server: ServerSocket? = null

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
            setBackgroundColor(Color.BLACK)
        }
        val gear = icon("⚙")
        val reload = icon("↻")
        bar.addView(gear); bar.addView(reload)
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
            hint = "عدد النوافذ"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("n", 4).toString())
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val apply = Button(this).apply {
            text = "تطبيق وتحميل"
            setOnClickListener { applySettings() }
        }

        val sizePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sizePanel.addView(slider("العرض", "wp", 96))
        sizePanel.addView(slider("الارتفاع", "hp", 62))

        val settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(sizePanel)
            addView(pageUrl); addView(countBox); addView(apply)
        }
        root.addView(settingsPanel)

        codeBox = EditText(this).apply {
            hint = "أكواد يدوية (مفصولة بمسافة)"
            setSingleLine()
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        val run = Button(this).apply {
            text = "نفّذ"
            setOnClickListener {
                dispatch(codeBox.text.toString().split(Regex("[\\s,;]+")).filter { it.length >= 8 })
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
                    val w = resources.displayMetrics.widthPixels * (prefs.getInt("wp", 96)) / 100
                    val h = resources.displayMetrics.heightPixels * (prefs.getInt("hp", 62)) / 100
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
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.userAgentString = settings.userAgentString.replace("; wv", "")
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
            if (codes.isNotEmpty()) runOnUiThread { dispatch(codes) }
            s.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                flush()
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun dispatch(codes: List<String>) {
        val n = minOf(codes.size, webs.size)
        for (i in 0 until n) webs[i].evaluateJavascript(JS.replace("__CODE__", JSONObject.quote(codes[i])), null)
    }

    override fun onDestroy() {
        try { server?.close() } catch (_: Exception) {}
        webs.forEach { it.destroy() }
        super.onDestroy()
    }

    companion object {
        private const val JS = """
        (function(code){
          var inp = Array.from(document.querySelectorAll('input')).find(function(i){
            return /كلمة مرور|password|pin|card/i.test(i.placeholder||'');
          }) || document.querySelector('input[type=text],input[type=password],input:not([type])');
          if(!inp) return;
          Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(inp, code);
          inp.dispatchEvent(new Event('input',{bubbles:true}));
          inp.dispatchEvent(new Event('change',{bubbles:true}));
          var tries = 0;
          (function go(){
            var btn = Array.from(document.querySelectorAll('button,[role=button],input[type=submit]')).find(function(b){
              return /تأكيد|confirm/i.test(b.innerText||b.value||'');
            });
            if(btn && !btn.disabled){ btn.click(); return; }
            if(++tries < 400) setTimeout(go, 4);
          })();
        })(__CODE__);
        """
    }
}
