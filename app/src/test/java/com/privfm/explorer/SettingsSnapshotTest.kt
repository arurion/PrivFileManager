// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.privfm.explorer.ui.SettingsUi
import com.privfm.explorer.util.AppPreferences
import org.junit.Rule
import org.junit.Test

/** 設定画面(2階層)を実部品で描画し、UI破綻を目視確認するためのスナップショット。 */
abstract class SettingsSnapshotBase(night: Boolean) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT
        ),
        theme = "Theme.PrivFileManager",
        showSystemUi = false
    )

    private val actions = object : SettingsUi.Actions {
        override fun engineStatusText(): String =
            "現在: Shizuku / Shizuku: 接続中 / Root: なし / ADB: 未接続"
        override fun adbStatusText(): String = "未設定です"
    }

    private fun screen(category: SettingsUi.Category?): View {
        AppPreferences.init(paparazzi.context)
        val density = paparazzi.context.resources.displayMetrics.density
        val root = LinearLayout(paparazzi.context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_environment)
        }
        // ツールバー相当の帯(実画面ではMaterialToolbar)
        root.addView(TextView(paparazzi.context).apply {
            text = category?.label ?: "設定"
            textSize = 20f
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * density).toInt(), 0, 0, 0)
            setBackgroundResource(R.drawable.bg_chrome_glass)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (56 * density).toInt()
            )
        })
        root.addView(
            SettingsUi.build(paparazzi.context, category, actions),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        return FrameLayout(paparazzi.context).apply { addView(root) }
    }

    @Test fun top() = paparazzi.snapshot(screen(null))
    @Test fun general() = paparazzi.snapshot(screen(SettingsUi.Category.GENERAL))
    @Test fun appearance() = paparazzi.snapshot(screen(SettingsUi.Category.APPEARANCE))
    @Test fun list() = paparazzi.snapshot(screen(SettingsUi.Category.LIST))
    @Test fun compression() = paparazzi.snapshot(screen(SettingsUi.Category.COMPRESSION))
    @Test fun permission() = paparazzi.snapshot(screen(SettingsUi.Category.PERMISSION))
    @Test fun other() = paparazzi.snapshot(screen(SettingsUi.Category.OTHER))
}

class SettingsLightSnapshotTest : SettingsSnapshotBase(night = false)
class SettingsDarkSnapshotTest : SettingsSnapshotBase(night = true)
