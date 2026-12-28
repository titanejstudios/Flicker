plugins {
    id("com.android.application") version "8.7.3" apply false
    id("com.android.library") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    // Sends the release build's name key (R8 mapping) to Sentry, so crash reports are readable.
    id("io.sentry.android.gradle") version "4.14.1" apply false
}
