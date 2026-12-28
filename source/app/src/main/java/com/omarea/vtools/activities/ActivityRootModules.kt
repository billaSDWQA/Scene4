package com.omarea.vtools.activities

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import com.omarea.common.shared.MagiskExtend
import com.omarea.common.shell.KeepShellPublic
import com.omarea.permissions.CheckRootStatus
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Read-only inventory of installed Magisk modules.
 *
 * This screen never installs, disables, removes, or executes a module.
 */
class ActivityRootModules : ActivityBase() {
    private lateinit var statusView: TextView
    private lateinit var moduleList: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var refreshButton: Button
    @Volatile private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_root_modules)
        setBackArrow()
        title = getString(R.string.menu_root_modules)

        statusView = findViewById(R.id.root_modules_status)
        moduleList = findViewById(R.id.root_modules_list)
        refreshButton = findViewById(R.id.root_modules_refresh)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        moduleList.adapter = adapter
        refreshButton.setOnClickListener { refreshModules() }
        refreshModules()
    }

    private fun refreshModules() {
        if (loading) return
        if (!CheckRootStatus.lastCheckResult) {
            statusView.text = getString(R.string.root_modules_need_root)
            adapter.clear()
            return
        }
        if (!MagiskExtend.magiskSupported()) {
            statusView.text = getString(R.string.root_modules_magisk_missing)
            adapter.clear()
            return
        }

        loading = true
        refreshButton.isEnabled = false
        statusView.text = getString(R.string.root_modules_loading)

        GlobalScope.launch(Dispatchers.IO) {
            val output = try {
                KeepShellPublic.doCmdSync(MODULE_LIST_COMMAND)
            } catch (ex: Exception) {
                "__MAGISK_MODULE_LIST_BEGIN__\n__READ_ERROR__${ex.message ?: "unknown"}"
            }
            val modules = parseModules(output)

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                loading = false
                refreshButton.isEnabled = true
                adapter.clear()
                modules.forEach { adapter.add(it.displayText()) }

                when {
                    output.contains("__NO_MODULE_DIR__") -> {
                        statusView.text = getString(R.string.root_modules_directory_missing)
                    }
                    output.contains("__READ_ERROR__") || !output.contains("__MAGISK_MODULE_LIST_BEGIN__") -> {
                        statusView.text = getString(R.string.root_modules_read_failed)
                    }
                    modules.isEmpty() -> {
                        statusView.text = getString(R.string.root_modules_empty)
                    }
                    else -> {
                        statusView.text = getString(R.string.root_modules_count, modules.size)
                    }
                }
            }
        }
    }

    private fun parseModules(output: String): List<ModuleEntry> {
        val result = ArrayList<ModuleEntry>()
        var current: ModuleEntry? = null

        fun flush() {
            current?.let { result.add(it) }
            current = null
        }

        output.replace("\r", "").lineSequence().forEach { line ->
            when {
                line.startsWith("__MODULE__") -> {
                    flush()
                    current = ModuleEntry(id = line.removePrefix("__MODULE__"))
                }
                line.startsWith("__NAME__") -> current?.name = line.removePrefix("__NAME__")
                line.startsWith("__VERSION__") -> current?.version = line.removePrefix("__VERSION__")
                line.startsWith("__AUTHOR__") -> current?.author = line.removePrefix("__AUTHOR__")
                line == "__STATE__disabled" -> current?.disabled = true
                line == "__STATE__remove" -> current?.pendingRemoval = true
            }
        }
        flush()
        return result.sortedBy { (it.name.ifBlank { it.id }).toLowerCase() }
    }

    private data class ModuleEntry(
        val id: String,
        var name: String = "",
        var version: String = "",
        var author: String = "",
        var disabled: Boolean = false,
        var pendingRemoval: Boolean = false
    ) {
        fun displayText(): String {
            val title = name.ifBlank { id }
            val versionText = if (version.isBlank()) "" else "  •  $version"
            val authorText = if (author.isBlank()) "" else "\n$author"
            val state = when {
                pendingRemoval -> "待重新啟動後移除"
                disabled -> "已停用"
                else -> "已啟用"
            }
            return "$title$versionText\n$id$authorText\n狀態：$state"
        }
    }

    companion object {
        private const val MODULE_LIST_COMMAND = """
            echo '__MAGISK_MODULE_LIST_BEGIN__'
            MOD_DIR='/data/adb/modules'
            if [ ! -d "${'$'}MOD_DIR" ]; then
                echo '__NO_MODULE_DIR__'
                exit 0
            fi
            for d in "${'$'}MOD_DIR"/*; do
                [ -d "${'$'}d" ] || continue
                [ -f "${'$'}d/module.prop" ] || continue
                id="${'$'}{d##*/}"
                printf '__MODULE__%s\n' "${'$'}id"
                while IFS= read -r line; do
                    case "${'$'}line" in
                        name=*) printf '__NAME__%s\n' "${'$'}{line#name=}" ;;
                        version=*) printf '__VERSION__%s\n' "${'$'}{line#version=}" ;;
                        author=*) printf '__AUTHOR__%s\n' "${'$'}{line#author=}" ;;
                    esac
                done < "${'$'}d/module.prop"
                [ -f "${'$'}d/disable" ] && printf '__STATE__disabled\n'
                [ -f "${'$'}d/remove" ] && printf '__STATE__remove\n'
            done
            exit 0
        """
    }
}
