package com.titanejstudios.tuner.ui

import com.titanejstudios.tuner.reportsToPlex
import com.titanejstudios.tuner.setPlexReports
import com.titanejstudios.tuner.TunerViewModel
import com.titanejstudios.tuner.cancelHealthCheck
import com.titanejstudios.tuner.runHealthCheck

/**
 * The settings people change most, together at the top of Settings. Each is a copy of a row in
 * its own group (search only finds the originals, so nothing shows twice).
 */
internal fun SettingsScope.quickSettings(vm: TunerViewModel) {
    item {
        SettingRow(
            "⬆ Update Flicker",
            subtitle = "This is ${vm.installedVersion}",
            onClick = { vm.openUpdates() },
        )
    }
    item {
        SettingRow(
            "Refresh channels and TV guide now",
            subtitle = vm.status ?: "Also happens by itself every night at about 4am",
            onClick = { vm.refresh() },
        )
    }
    item {
        SettingRow(
            "⚡ Speed test",
            subtitle = "Your internet, your TV provider and Plex – is it fast enough for HD and 4K?",
            detail = vm.speedHistory.firstOrNull()?.substringAfter(" · ")?.substringBefore(" · provider") ?: "",
            onClick = { vm.speedTestOpen = true },
        )
    }
    item {
        SettingRow(
            "Smoother start",
            subtitle = "Waits for a few seconds of video before playing, and longer after a drop-out: fewer stops, slower channel changes (from the next start)",
            detail = if (vm.smoothStart) "On" else "Off",
            onClick = { vm.toggleSmoothStart() },
        )
    }
    item {
        val progress = vm.healthProgress
        SettingRow(
            if (progress != null) "Stop checking channels" else "Check which channels are offline",
            subtitle = progress ?: "Shared with the other devices in this house",
            onClick = { if (progress != null) vm.cancelHealthCheck() else vm.runHealthCheck() },
        )
    }
    item {
        SettingRow(
            "🪶 Lite mode",
            subtitle = "For older sticks short of memory",
            detail = when (vm.liteChoice) {
                "on" -> "On"
                "off" -> "Off"
                else -> if (com.titanejstudios.tuner.data.Lite.lowMemoryDevice) "Auto (on)" else "Auto (off)"
            },
            onClick = { vm.cycleLite() },
        )
    }
    if (vm.youTubeAllowed && !vm.activeProfile.kids) item {
        SettingRow(
            "Play YouTube videos in",
            subtitle = "The YouTube app is smoother on older sticks; Flicker keeps your place, skips sponsors and has Up next",
            detail = vm.ytPlayInLabel,
            onClick = { vm.cycleYtPlayIn() },
        )
    }
    item { SettingRow("Subtitle size", detail = vm.subtitleSizeLabel, onClick = { vm.cycleSubtitleSize() }) }
    item {
        SettingRow(
            "Night mode",
            subtitle = "Quieter loud bits, clearer speech",
            detail = if (vm.nightMode) "On" else "Off",
            onClick = { vm.toggleNightMode() },
        )
    }
    item { SettingRow("Sleep timer", detail = vm.sleepLabel, onClick = { vm.setSleepTimer(if (vm.sleepAt == 0L) 60 else 0) }) }
    // With one Plex account: where this profile's Plex watching goes.
    if (vm.plexLinked && vm.plexUserNameOf(vm.activeProfile.id).isEmpty()) item {
        val p = vm.activeProfile
        SettingRow(
            "Plex history for ${p.name}",
            subtitle = "Your Plex account, or kept in Flicker just for this profile",
            detail = (if (vm.reportsToPlex(p)) "Plex account" else "Just in Flicker") + if (p.plexReports == -1) " (auto)" else "",
            onClick = { vm.setPlexReports(p.id, if (vm.reportsToPlex(p)) 0 else 1) },
        )
    }
}
