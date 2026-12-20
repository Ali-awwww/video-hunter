package com.abumuadh.videohunter

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression (كونان المراجع، task_d8c2afcc3a60bca70df69171a85571db):
 * the application element declared neither android:allowBackup nor
 * dataExtractionRules, so backup defaulted ON and filesDir contents —
 * fallback-saved videos (filesDir/صائد الفيديو when external storage is
 * absent) and the extracted yt-dlp engine files — entered cloud backup /
 * device transfer, although the app keeps no state or preferences worth
 * backing up and one large video alone exceeds the 25MB backup quota.
 * Backup must stay explicitly off.
 */
class ManifestBackupTest {
    private fun manifest(): String {
        for (path in listOf(
            "src/main/AndroidManifest.xml",
            "app/src/main/AndroidManifest.xml",
        )) {
            val f = File(path)
            if (f.exists()) return f.readText()
        }
        error("AndroidManifest.xml not found")
    }

    @Test fun applicationDisablesBackup() {
        val application = Regex("<application\\b[^>]*>", RegexOption.DOT_MATCHES_ALL)
            .find(manifest())?.value ?: error("no <application> element in manifest")
        assertTrue(
            "application must declare android:allowBackup=\"false\": $application",
            application.contains("""android:allowBackup="false""""),
        )
    }
}
