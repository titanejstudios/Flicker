package com.titanejstudios.tuner.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Line icons instead of emoji. Labels throughout the app still start with an emoji ("📺 Watch on
 * TV"); [split] takes it off and gives the matching icon (or none), so buttons, menus and settings
 * show one consistent set of icons. Shared with the PC app.
 */
object Glyphs {
    @Suppress("DEPRECATION")
    private val map: Map<String, ImageVector> by lazy {
        mapOf(
            "▶" to Icons.Outlined.PlayArrow, "▶️" to Icons.Outlined.PlayArrow, "⏯" to Icons.Outlined.PlayArrow,
            "⏸" to Icons.Outlined.Pause, "⏭" to Icons.Outlined.SkipNext, "⏮" to Icons.Outlined.SkipPrevious,
            "⏪" to Icons.Outlined.FastRewind, "⏩" to Icons.Outlined.FastForward, "⏺" to Icons.Outlined.FiberManualRecord,
            "●" to Icons.Outlined.FiberManualRecord, "🔴" to Icons.Outlined.FiberManualRecord,
            "✓" to Icons.Outlined.Check, "✔" to Icons.Outlined.Check, "✕" to Icons.Outlined.Close, "✗" to Icons.Outlined.Close, "❌" to Icons.Outlined.Close,
            "📺" to Icons.Outlined.Tv, "📱" to Icons.Outlined.PhoneAndroid, "💻" to Icons.Outlined.Computer,
            "★" to Icons.Outlined.Star, "⭐" to Icons.Outlined.Star, "☆" to Icons.Outlined.StarBorder,
            "🔒" to Icons.Outlined.Lock, "🔓" to Icons.Outlined.LockOpen, "🔑" to Icons.Outlined.Key,
            "🔍" to Icons.Outlined.Search, "🔎" to Icons.Outlined.Search,
            "⏰" to Icons.Outlined.Alarm, "⏱" to Icons.Outlined.Timer, "🔔" to Icons.Outlined.Notifications,
            "⚽" to Icons.Outlined.SportsSoccer, "🏉" to Icons.Outlined.SportsRugby, "🏏" to Icons.Outlined.SportsCricket,
            "🏎" to Icons.Outlined.SportsMotorsports, "🏆" to Icons.Outlined.EmojiEvents,
            "🛠" to Icons.Outlined.Build, "🔧" to Icons.Outlined.Build, "⚙" to Icons.Outlined.Settings,
            "↺" to Icons.Outlined.Replay, "↻" to Icons.Outlined.Refresh, "🔁" to Icons.Outlined.Repeat, "🔄" to Icons.Outlined.Sync,
            "🎤" to Icons.Outlined.Mic, "🗣" to Icons.Outlined.RecordVoiceOver,
            "🕘" to Icons.Outlined.History, "🕒" to Icons.Outlined.Schedule, "🕐" to Icons.Outlined.Schedule,
            "🎬" to Icons.Outlined.Movie, "🎞" to Icons.Outlined.Movie, "📚" to Icons.Outlined.VideoLibrary,
            "🌙" to Icons.Outlined.Bedtime, "☀" to Icons.Outlined.LightMode,
            "👍" to Icons.Outlined.ThumbUp, "👎" to Icons.Outlined.ThumbDown,
            "🧸" to Icons.Outlined.ChildCare, "👪" to Icons.Outlined.FamilyRestroom, "👫" to Icons.Outlined.Group, "👤" to Icons.Outlined.Person,
            "⬇" to Icons.Outlined.Download, "⬆" to Icons.Outlined.Upload, "▲" to Icons.Outlined.KeyboardArrowUp, "▼" to Icons.Outlined.KeyboardArrowDown,
            "◀" to Icons.Outlined.ChevronLeft, "←" to Icons.Outlined.ArrowBack, "→" to Icons.Outlined.ArrowForward,
            "☰" to Icons.Outlined.Menu, "⋮" to Icons.Outlined.MoreVert,
            "📅" to Icons.Outlined.CalendarMonth, "🗓" to Icons.Outlined.CalendarMonth,
            "⚠" to Icons.Outlined.WarningAmber, "ℹ" to Icons.Outlined.Info,
            "🪶" to Icons.Outlined.Speed, "⚡" to Icons.Outlined.Bolt, "🚀" to Icons.Outlined.RocketLaunch,
            "🎲" to Icons.Outlined.Casino, "🔖" to Icons.Outlined.Bookmark, "📷" to Icons.Outlined.PhotoCamera, "🖼" to Icons.Outlined.Image,
            "🗑" to Icons.Outlined.Delete, "📍" to Icons.Outlined.Place, "🎄" to Icons.Outlined.Celebration, "🎉" to Icons.Outlined.Celebration,
            "☁" to Icons.Outlined.Cloud, "🎧" to Icons.Outlined.Headphones, "🎁" to Icons.Outlined.CardGiftcard,
            "🔊" to Icons.Outlined.VolumeUp, "🔈" to Icons.Outlined.VolumeDown, "🔇" to Icons.Outlined.VolumeOff,
            "📶" to Icons.Outlined.Wifi, "🔗" to Icons.Outlined.Link, "🏠" to Icons.Outlined.Home,
            "➕" to Icons.Outlined.Add, "＋" to Icons.Outlined.Add, "🎨" to Icons.Outlined.Palette, "✨" to Icons.Outlined.AutoAwesome,
            "⇅" to Icons.Outlined.SwapVert, "🎯" to Icons.Outlined.TrackChanges, "✏" to Icons.Outlined.Edit,
            "🙈" to Icons.Outlined.VisibilityOff, "🐶" to Icons.Outlined.Pets, "🧹" to Icons.Outlined.CleaningServices,
            "💬" to Icons.Outlined.ChatBubbleOutline, "📋" to Icons.Outlined.ContentPaste, "📝" to Icons.Outlined.EditNote,
            "📊" to Icons.Outlined.BarChart, "📈" to Icons.Outlined.TrendingUp, "🔥" to Icons.Outlined.Whatshot,
            "🎵" to Icons.Outlined.MusicNote, "📻" to Icons.Outlined.Radio, "🚗" to Icons.Outlined.DirectionsCar,
            "🌍" to Icons.Outlined.Public, "🌐" to Icons.Outlined.Language, "📡" to Icons.Outlined.SettingsInputAntenna,
            "💾" to Icons.Outlined.Save, "📂" to Icons.Outlined.FolderOpen, "📁" to Icons.Outlined.Folder,
            "🆘" to Icons.Outlined.Help, "❓" to Icons.Outlined.HelpOutline, "💡" to Icons.Outlined.Lightbulb,
            "🧪" to Icons.Outlined.Science, "🩺" to Icons.Outlined.HealthAndSafety, "🔬" to Icons.Outlined.Search,
            "📨" to Icons.Outlined.Email, "✉" to Icons.Outlined.Email, "📤" to Icons.Outlined.Share, "📦" to Icons.Outlined.Inventory2,
            "⭮" to Icons.Outlined.Refresh, "⛶" to Icons.Outlined.Fullscreen, "🎮" to Icons.Outlined.SportsEsports,
            // YouTube's Explore categories.
            "📰" to Icons.Outlined.Newspaper, "😂" to Icons.Outlined.SentimentVerySatisfied, "🎭" to Icons.Outlined.TheaterComedy,
            "✈" to Icons.Outlined.Flight, "🎓" to Icons.Outlined.School, "🍳" to Icons.Outlined.Restaurant,
            "🎙" to Icons.Outlined.Podcasts, "🐾" to Icons.Outlined.Pets, "😴" to Icons.Outlined.Bedtime, "📌" to Icons.Outlined.PushPin,
            "🧭" to Icons.Outlined.Explore,
        )
    }

    private fun isSymbol(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF || cp in 0x2190..0x21FF || cp in 0x2300..0x23FF || cp in 0x25A0..0x27BF ||
            cp in 0x2B00..0x2BFF || cp == 0xFE0F || cp == 0x200D || cp in 0x1F3FB..0x1F3FF || cp == 0x2139 || cp == 0xFF0B

    /** The leading emoji (if any) as an icon, and the rest of the label. */
    fun split(label: String): Pair<ImageVector?, String> {
        var i = 0
        while (i < label.length) {
            val cp = label.codePointAt(i)
            if (!isSymbol(cp)) break
            i += Character.charCount(cp)
        }
        if (i == 0) return null to label
        val sym = label.substring(0, i)
        val rest = label.substring(i).trimStart()
        val base = sym.replace("️", "")
        val icon = map[sym] ?: map[base] ?: map[base.take(Character.charCount(base.codePointAt(0)))]
        return icon to rest
    }
}
