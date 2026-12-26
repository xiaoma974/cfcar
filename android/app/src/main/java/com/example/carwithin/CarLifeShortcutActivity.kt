package com.example.carwithin

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import java.util.UUID

internal enum class CarLifeShortcut(val id: String, val label: String, val icon: Int) {
    START("start_carlife", "启动 CarLife", R.drawable.ic_output_screen),
    STOP("stop_carlife", "停止 CarLife", R.drawable.ic_stop_screen);

    companion object {
        private const val REQUEST = "com.example.carwithin.extra.CARLIFE_SHORTCUT_REQUEST"
        // Give the trampoline its own short-lived task. Reusing a finished shortcut task
        // can bring its existing main window forward without delivering the command again.
        private const val ENTRY_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        private var pending: Pair<String, CarLifeShortcut>? = null

        fun publish(activity: Activity) {
            val manager = activity.getSystemService(ShortcutManager::class.java) ?: return
            runCatching {
                if (manager.isRateLimitingActive || manager.maxShortcutCountPerActivity < entries.size) return
                val registered = manager.dynamicShortcuts
                if (entries.all { command ->
                        registered.any { shortcut ->
                            shortcut.id == command.id && shortcut.intent?.flags == ENTRY_FLAGS
                        }
                    }) return
                manager.addDynamicShortcuts(entries.map { command ->
                    ShortcutInfo.Builder(activity, command.id)
                        .setShortLabel(command.label)
                        .setIcon(Icon.createWithResource(activity, command.icon))
                        .setIntent(Intent(activity, CarLifeShortcutActivity::class.java)
                            .setAction(command.id)
                            .addFlags(ENTRY_FLAGS))
                        .build()
                })
            }
        }

        fun forward(activity: Activity, command: CarLifeShortcut) {
            val request = UUID.randomUUID().toString()
            pending = request to command
            activity.startActivity(Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(REQUEST, request))
        }

        fun consume(intent: Intent): CarLifeShortcut? {
            val (request, command) = pending ?: return null
            if (intent.getStringExtra(REQUEST) != request) return null
            // A request is usable once, only after the private shortcut Activity issues it.
            pending = null
            intent.removeExtra(REQUEST)
            return command
        }
    }
}

class CarLifeShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CarLifeShortcut.entries.firstOrNull { it.id == intent.action }?.let {
            CarLifeShortcut.forward(this, it)
        }
        finish()
    }
}
