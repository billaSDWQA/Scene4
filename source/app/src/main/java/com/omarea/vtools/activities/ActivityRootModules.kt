package com.omarea.vtools.activities

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import com.omarea.library.root.MagiskRootModuleBackend
import com.omarea.library.root.RootModuleLoadStatus
import com.omarea.permissions.CheckRootStatus
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Read-only inventory screen for installed Magisk modules.
 * All Root shell work is delegated to a background-thread backend.
 */
class ActivityRootModules : ActivityBase() {
    private lateinit var statusView: TextView
    private lateinit var moduleList: ListView
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var refreshButton: Button
    private val backend = MagiskRootModuleBackend()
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

        loading = true
        refreshButton.isEnabled = false
        statusView.text = getString(R.string.root_modules_loading)

        GlobalScope.launch(Dispatchers.IO) {
            val snapshot = backend.readInstalledModules()
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                loading = false
                refreshButton.isEnabled = true
                adapter.clear()
                snapshot.modules.forEach { adapter.add(it.displayText()) }

                when (snapshot.status) {
                    RootModuleLoadStatus.ROOT_PROVIDER_UNAVAILABLE -> {
                        statusView.text = getString(R.string.root_modules_magisk_missing)
                    }
                    RootModuleLoadStatus.MODULE_DIRECTORY_MISSING -> {
                        statusView.text = getString(R.string.root_modules_directory_missing)
                    }
                    RootModuleLoadStatus.READ_FAILED -> {
                        statusView.text = getString(R.string.root_modules_read_failed)
                    }
                    RootModuleLoadStatus.SUCCESS -> {
                        statusView.text = if (snapshot.modules.isEmpty()) {
                            getString(R.string.root_modules_empty)
                        } else {
                            getString(R.string.root_modules_count, snapshot.modules.size)
                        }
                    }
                }
            }
        }
    }
}
