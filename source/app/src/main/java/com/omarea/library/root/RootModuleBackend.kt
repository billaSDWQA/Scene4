package com.omarea.library.root

import com.omarea.common.shared.MagiskExtend
import com.omarea.common.shell.KeepShellPublic
import java.util.Locale

/**
 * Read-only information about a Root provider's installed modules.
 * Implementations must not install, disable, remove, or execute modules.
 */
interface RootModuleBackend {
    fun readInstalledModules(): RootModuleSnapshot
}

enum class RootModuleLoadStatus {
    SUCCESS,
    ROOT_PROVIDER_UNAVAILABLE,
    MODULE_DIRECTORY_MISSING,
    READ_FAILED
}

data class RootModuleInfo(
    val id: String,
    val name: String = "",
    val version: String = "",
    val author: String = "",
    val disabled: Boolean = false,
    val pendingRemoval: Boolean = false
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

data class RootModuleSnapshot(
    val status: RootModuleLoadStatus,
    val modules: List<RootModuleInfo> = emptyList()
)

/**
 * First provider adapter: Magisk.
 *
 * The backend is deliberately read-only. Future KernelSU/APatch adapters can
 * implement RootModuleBackend without changing the screen or legacy APIs.
 */
class MagiskRootModuleBackend : RootModuleBackend {
    override fun readInstalledModules(): RootModuleSnapshot {
        val supported = try {
            MagiskExtend.magiskSupported()
        } catch (ex: Exception) {
            false
        }
        if (!supported) {
            return RootModuleSnapshot(RootModuleLoadStatus.ROOT_PROVIDER_UNAVAILABLE)
        }

        val output = try {
            KeepShellPublic.doCmdSync(MODULE_LIST_COMMAND)
        } catch (ex: Exception) {
            return RootModuleSnapshot(RootModuleLoadStatus.READ_FAILED)
        }

        if (output.contains("__NO_MODULE_DIR__")) {
            return RootModuleSnapshot(RootModuleLoadStatus.MODULE_DIRECTORY_MISSING)
        }
        if (!output.contains("__MAGISK_MODULE_LIST_BEGIN__") ||
            !output.contains("__MAGISK_MODULE_LIST_END__")) {
            return RootModuleSnapshot(RootModuleLoadStatus.READ_FAILED)
        }

        return RootModuleSnapshot(
            RootModuleLoadStatus.SUCCESS,
            parseModules(output)
        )
    }

    private fun parseModules(output: String): List<RootModuleInfo> {
        val result = ArrayList<RootModuleInfo>()
        var current: MutableModule? = null

        fun flush() {
            current?.let {
                result.add(
                    RootModuleInfo(
                        id = it.id,
                        name = it.name,
                        version = it.version,
                        author = it.author,
                        disabled = it.disabled,
                        pendingRemoval = it.pendingRemoval
                    )
                )
            }
            current = null
        }

        output.replace("\r", "").lineSequence().forEach { line ->
            when {
                line.startsWith("__MODULE__") -> {
                    flush()
                    current = MutableModule(id = line.removePrefix("__MODULE__"))
                }
                line.startsWith("__NAME__") -> current?.name = line.removePrefix("__NAME__")
                line.startsWith("__VERSION__") -> current?.version = line.removePrefix("__VERSION__")
                line.startsWith("__AUTHOR__") -> current?.author = line.removePrefix("__AUTHOR__")
                line == "__STATE__disabled" -> current?.disabled = true
                line == "__STATE__remove" -> current?.pendingRemoval = true
            }
        }
        flush()
        return result.sortedBy { (it.name.ifBlank { it.id }).toLowerCase(Locale.ROOT) }
    }

    private data class MutableModule(
        val id: String,
        var name: String = "",
        var version: String = "",
        var author: String = "",
        var disabled: Boolean = false,
        var pendingRemoval: Boolean = false
    )

    companion object {
        private const val MODULE_LIST_COMMAND = """
            printf '__MAGISK_MODULE_LIST_BEGIN__\n'
            MOD_DIR='/data/adb/modules'
            if [ -d "${'$'}MOD_DIR" ]; then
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
            else
                printf '__NO_MODULE_DIR__\n'
            fi
            printf '__MAGISK_MODULE_LIST_END__\n'
        """
    }
}
