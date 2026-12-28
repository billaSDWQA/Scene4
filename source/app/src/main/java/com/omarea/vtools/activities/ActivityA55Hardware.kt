package com.omarea.vtools.activities

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.omarea.vtools.services.A55PerformanceService
import android.widget.Button
import android.widget.TextView
import com.omarea.library.hardware.A55HardwareBackend
import com.omarea.library.hardware.A55HardwareSnapshot
import com.omarea.library.hardware.HardwareProbeStatus
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A55-only, read-only hardware diagnostics screen.
 * It never writes to sysfs/procfs nodes.
 */
class ActivityA55Hardware : ActivityBase() {
    private lateinit var statusView: TextView
    private lateinit var reportView: TextView
    private lateinit var refreshButton: Button
    private lateinit var controllerStatus: TextView
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusPoll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val prefs = getSharedPreferences(A55PerformanceService.PREFS, MODE_PRIVATE)
            val mode = prefs.getString(A55PerformanceService.KEY_MODE, null)
            val status = prefs.getString(A55PerformanceService.KEY_STATUS, null)
            val modeLabel = when (mode) {
                A55PerformanceService.MODE_POWER_SAVE -> "省電"
                A55PerformanceService.MODE_BALANCED -> "均衡"
                A55PerformanceService.MODE_PERFORMANCE -> "性能"
                A55PerformanceService.MODE_AGGRESSIVE -> "激進"
                else -> null
            }
            controllerStatus.text = if (modeLabel != null) {
                "模式：$modeLabel\n" + (status ?: "等待控制器回報")
            } else {
                "調度狀態：尚未啟動"
            }
            statusHandler.postDelayed(this, 2500L)
        }
    }
    private val backend = A55HardwareBackend()
    @Volatile private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_a55_hardware)
        setBackArrow()
        title = "A55 雙模式調度"

        statusView = findViewById(R.id.a55_hardware_status)
        reportView = findViewById(R.id.a55_hardware_report)
        controllerStatus = findViewById(R.id.a55_controller_status)
        statusHandler.post(statusPoll)
        refreshButton = findViewById(R.id.a55_hardware_refresh)
        refreshButton.setOnClickListener { refreshSnapshot() }

        findViewById<Button>(R.id.a55_power_save).setOnClickListener {
            A55PerformanceService.start(this, false)
            Toast.makeText(this, "已啟動省電調度", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.a55_aggressive).setOnClickListener {
            A55PerformanceService.start(this, true)
            Toast.makeText(this, "已啟動激進動態調度", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.a55_stop).setOnClickListener {
            A55PerformanceService.stop(this)
            Toast.makeText(this, "正在停止並還原原始參數", Toast.LENGTH_SHORT).show()
        }

        refreshSnapshot()
    }

    private fun refreshSnapshot() {
        if (loading) return
        loading = true
        refreshButton.isEnabled = false
        statusView.text = getString(R.string.a55_hardware_scanning)
        reportView.text = ""

        GlobalScope.launch(Dispatchers.IO) {
            val snapshot = backend.discover()
            val report = formatSnapshot(snapshot)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                loading = false
                refreshButton.isEnabled = true
                statusView.text = when (snapshot.status) {
                    HardwareProbeStatus.TARGET_MODEL_MATCH -> getString(R.string.a55_hardware_model_match)
                    HardwareProbeStatus.OTHER_DEVICE -> getString(R.string.a55_hardware_other_device)
                    HardwareProbeStatus.ROOT_NOT_AVAILABLE -> getString(R.string.a55_hardware_root_required)
                    HardwareProbeStatus.READ_FAILED -> getString(R.string.a55_hardware_read_failed)
                    HardwareProbeStatus.SUCCESS -> getString(R.string.a55_hardware_scan_complete, snapshot.nodes.size)
                }
                reportView.text = report
            }
        }
    }

    override fun onDestroy() {
        statusHandler.removeCallbacks(statusPoll)
        super.onDestroy()
    }

    private fun formatSnapshot(snapshot: A55HardwareSnapshot): String {
        val output = StringBuilder()
        val identity = snapshot.identity
        output.append("Device identity\n")
        output.append("Manufacturer: ").append(identity.manufacturer).append('\n')
        output.append("Model: ").append(identity.model).append('\n')
        output.append("Product: ").append(identity.product).append('\n')
        output.append("Device: ").append(identity.device).append('\n')
        output.append("Board: ").append(identity.board).append('\n')
        output.append("Hardware: ").append(identity.hardware).append('\n')
        output.append("Fingerprint: ").append(identity.fingerprint).append("\n\n")

        output.append("CPU load (sample interval: 250 ms)\n")
        if (snapshot.cpuLoads.isEmpty()) {
            output.append("CPU load: unavailable\n")
        } else {
            snapshot.cpuLoads.forEach { load ->
                output.append(load.core).append(": ")
                    .append(String.format(java.util.Locale.US, "%.1f%%", load.loadPercent))
                    .append('\n')
            }
        }

        output.append("\nGPU load: unavailable (no validated utilization source)\n")
        output.append("Read-only node discovery\n")
        if (snapshot.nodes.isEmpty()) {
            output.append("No node results. Check the status above.\n")
        }
        snapshot.nodes.forEach { node ->
            output.append("\n").append(node.path).append('\n')
            if (!node.exists) {
                output.append("State: missing\n")
            } else {
                output.append("Readable: ").append(node.readable).append('\n')
                output.append("Writable access check: ").append(node.writable)
                    .append(" (no write attempted)\n")
                if (node.value.isNotBlank()) {
                    val value = if (node.value.length > 1600) {
                        node.value.substring(0, 1600) + "\n...[truncated]"
                    } else {
                        node.value
                    }
                    output.append("Value:\n").append(value).append('\n')
                }
            }
        }
        return output.toString()
    }
}
