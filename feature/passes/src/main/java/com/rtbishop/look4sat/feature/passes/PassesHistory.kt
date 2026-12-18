/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.feature.passes

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** How many hours of already finished passes are kept in the pass list (0 = none) */
object PassesHistory {
    private var prefs: SharedPreferences? = null

    var hoursBack by mutableIntStateOf(3)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("look4sat_passes_history", Context.MODE_PRIVATE)
        prefs = p
        hoursBack = p.getInt("hoursBack", 3).coerceIn(0, 72)
    }

    fun updateHoursBack(value: Int) {
        hoursBack = value.coerceIn(0, 72)
        prefs?.edit()?.putInt("hoursBack", hoursBack)?.apply()
    }
}
