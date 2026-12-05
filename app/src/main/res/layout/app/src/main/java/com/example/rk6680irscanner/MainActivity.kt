package com.example.rk6680irscanner

import android.content.Context
import android.hardware.ConsumerIrManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private var irManager: ConsumerIrManager? = null
    private lateinit var tvIrStatus: TextView
    private lateinit var tvCurrentCode: TextView
    private lateinit var etStartIndex: EditText
    private lateinit var etDelayMs: EditText
    private lateinit var tvHistoryTitle: TextView
    private lateinit var tvHistoryList: TextView
    private lateinit var tvDebugLog: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var currentCmd = 0
    private var scanning = false
    private var stepDelayMs = 1000L

    private data class SavedCode(
        val cmd: Int,
        val hexPair: String,
        val note: String
    )

    private val savedList = mutableListOf<SavedCode>()

    private val scanTask = object : Runnable {
        override fun run() {
            if (!scanning) return

            try {
                updateUi()
                sendNec(0xFF, currentCmd)
                tvDebugLog.text = "Sent NEC 0xFF cmd=0x${hex2(currentCmd)} ($currentCmd/255)"

                if (currentCmd < 255) {
                    currentCmd++
                    handler.postDelayed(this, stepDelayMs)
                } else {
                    stopScan()
                    tvDebugLog.text = "Scan finished: 0 to 255."
                    toast("256 codes scan completed.")
                }
            } catch (e: Exception) {
                stopScan()
                tvDebugLog.text = "Scan error: ${e.message ?: "Unknown"}"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)
            bindViews()
            initIr()
            loadSaved()
            bindActions()
            updateUi()
            renderSaved()
        } catch (e: Exception) {
            toast("Init error: ${e.message ?: "Error"}")
        }
    }

    private fun bindViews() {
        tvIrStatus = findViewById(R.id.tvIrStatus)
        tvCurrentCode = findViewById(R.id.tvCurrentCode)
        etStartIndex = findViewById(R.id.etStartIndex)
        etDelayMs = findViewById(R.id.etDelayMs)
        tvHistoryTitle = findViewById(R.id.tvHistoryTitle)
        tvHistoryList = findViewById(R.id.tvHistoryList)
        tvDebugLog = findViewById(R.id.tvDebugLog)
    }

    private fun initIr() {
        val mgr = getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
        irManager = mgr
        val hasEmitter = mgr != null && mgr.hasIrEmitter()
        tvIrStatus.text = if (hasEmitter) {
            "IR Emitter: Available (NEC 38kHz, Addr 0xFF)"
        } else {
            "IR Emitter: Not found on this device"
        }
    }

    private fun bindActions() {
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            if (scanning) return@setOnClickListener
            val startVal = etStartIndex.text.toString().trim().toIntOrNull()
            if (startVal != null && startVal in 0..255) {
                currentCmd = startVal
            }
            val delayVal = etDelayMs.text.toString().trim().toLongOrNull()
            stepDelayMs = if (delayVal != null && delayVal >= 250L) delayVal else 1000L

            scanning = true
            handler.removeCallbacks(scanTask)
            handler.post(scanTask)
        }

        findViewById<Button>(R.id.btnPause).setOnClickListener {
            stopScan()
            tvDebugLog.text = "Stopped at cmd=$currentCmd (0x${hex2(currentCmd)})"
        }

        findViewById<Button>(R.id.btnPrev).setOnClickListener {
            stopScan()
            if (currentCmd > 0) currentCmd--
            updateUi()
            sendNec(0xFF, currentCmd)
            tvDebugLog.text = "Sent Prev cmd=0x${hex2(currentCmd)}"
        }

        findViewById<Button>(R.id.btnNext).setOnClickListener {
            stopScan()
            updateUi()
            sendNec(0xFF, currentCmd)
            tvDebugLog.text = "Sent cmd=0x${hex2(currentCmd)}"
            if (currentCmd < 255) {
                currentCmd++
                updateUi()
            }
        }

        findViewById<Button>(R.id.btnHit).setOnClickListener {
            stopScan()
            val activeCmd = if (currentCmd > 0) currentCmd - 1 else 0
            showSaveDialog(activeCmd)
        }

        findViewById<Button>(R.id.btnExport).setOnClickListener {
            exportTxt()
        }

        findViewById<Button>(R.id.btnClear).setOnClickListener {
            stopScan()
            savedList.clear()
            persistSaved()
            renderSaved()
            tvDebugLog.text = "Cleared saved codes."
        }
    }

    private fun stopScan() {
        scanning = false
        handler.removeCallbacks(scanTask)
    }

    private fun showSaveDialog(cmdToSave: Int) {
        val codeLabel = formatNecPair(0xFF, cmdToSave)
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "Function (e.g. Vol+, Mode, Next)"
        }

        AlertDialog.Builder(this)
            .setTitle("Save $codeLabel")
            .setMessage("Command index: $cmdToSave (0x${hex2(cmdToSave)})")
            .setView(edit)
            .setPositiveButton("Save") { _, _ ->
                val note = edit.text.toString().trim().ifEmpty { "Working" }
                savedList.add(SavedCode(cmdToSave, codeLabel, note))
                persistSaved()
                renderSaved()
                toast("Saved $codeLabel")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportTxt() {
        if (savedList.isEmpty()) {
            toast("No codes saved yet.")
            return
        }

        val text = buildString {
            appendLine("NEC 0xFF Working Commands")
            appendLine("-------------------------")
            savedList.forEachIndexed { i, item ->
                appendLine("${i + 1}. ${item.hexPair} | dec=${item.cmd} | ${item.note}")
            }
        }

        try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "nec_0xff_256_hits.txt")
            FileOutputStream(outFile).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            toast("Exported to Downloads/nec_0xff_256_hits.txt")
        } catch (e: Exception) {
            tvDebugLog.text = "Export error: ${e.message ?: "Failed"}"
            toast("Export failed")
        }
    }

    private fun sendNec(addrByte: Int, cmdByte: Int) {
        val mgr = irManager ?: return
        if (!mgr.hasIrEmitter()) return

        val a = addrByte and 0xFF
        val aInv = a.inv() and 0xFF
        val c = cmdByte and 0xFF
        val cInv = c.inv() and 0xFF

        val frame = intArrayOf(a, aInv, c, cInv)
        val pattern = ArrayList<Int>(67)
        pattern.add(9000)
        pattern.add(4500)

        for (b in frame) {
            for (bit in 0 until 8) {
                val one = ((b shr bit) and 1) == 1
                pattern.add(560)
                pattern.add(if (one) 1690 else 560)
            }
        }
        pattern.add(560)

        mgr.transmit(38000, pattern.toIntArray())
    }

    private fun updateUi() {
        val cHex = hex2(currentCmd)
        val cInvHex = hex2(currentCmd.inv() and 0xFF)
        tvCurrentCode.text = "0xFF 0x$cHex$cInvHex ($currentCmd / 255)"
    }

    private fun formatNecPair(addrByte: Int, cmdByte: Int): String {
        val aHex = hex2(addrByte)
        val cHex = hex2(cmdByte)
        val cInvHex = hex2(cmdByte.inv() and 0xFF)
        return "0x$aHex 0x$cHex$cInvHex"
    }

    private fun hex2(v: Int): String = String.format(Locale.US, "%02X", v and 0xFF)

    private fun persistSaved() {
        val arr = JSONArray()
        for (item in savedList) {
            arr.put(JSONObject().apply {
                put("cmd", item.cmd)
                put("hexPair", item.hexPair)
                put("note", item.note)
            })
        }
        getSharedPreferences("nec_scanner_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("saved_json", arr.toString())
            .apply()
    }

    private fun loadSaved() {
        savedList.clear()
        val raw = getSharedPreferences("nec_scanner_prefs", Context.MODE_PRIVATE)
            .getString("saved_json", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val hexPair = obj.optString("hexPair", "")
                if (hexPair.isNotEmpty()) {
                    savedList.add(
                        SavedCode(
                            cmd = obj.optInt("cmd", 0),
                            hexPair = hexPair,
                            note = obj.optString("note", "Working")
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun renderSaved() {
        tvHistoryTitle.text = "Saved Codes (${savedList.size})"
        tvHistoryList.text = if (savedList.isEmpty()) {
            "None yet."
        } else {
            savedList.mapIndexed { idx, s ->
                "${idx + 1}. ${s.hexPair} (${s.cmd}) - ${s.note}"
            }.joinToString("\n")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        stopScan()
        super.onPause()
    }

    override fun onDestroy() {
        stopScan()
        super.onDestroy()
    }
}
