package com.becoming.dashboard.platform

import android.content.Context
import com.becoming.dashboard.data.migration.RawLegacySnapshot

object LegacySnapshotCollector {
    /**
     * Read-only snapshot collection from existing v39 native stores BEFORE any write or new-user seed.
     */
    fun collectNativeLegacySnapshots(context: Context): List<RawLegacySnapshot> {
        val result = mutableListOf<RawLegacySnapshot>()
        val prefs = context.getSharedPreferences("becoming_storage", Context.MODE_PRIVATE)
        val primary = prefs.getString("@becoming/journey/v1", null)
        if (!primary.isNullOrBlank() && primary.length > 10) {
            result.add(RawLegacySnapshot("shared_prefs:@becoming/journey/v1", primary))
        }
        val backup = prefs.getString("@becoming/journey/v1/backup", null)
        if (!backup.isNullOrBlank() && backup.length > 10) {
            result.add(RawLegacySnapshot("shared_prefs:@becoming/journey/v1/backup", backup))
        }
        return result
    }
}
