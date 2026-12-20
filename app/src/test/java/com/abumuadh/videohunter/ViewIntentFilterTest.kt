package com.abumuadh.videohunter

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression (كونان المراجع، task_5c6c04619eec6c0c8c286789cd3b09c6):
 * extractSharedUrl already handled ACTION_VIEW via intent.dataString, but
 * the manifest declared only MAIN/LAUNCHER and SEND text/plain, so that
 * branch was dead and the app never appeared when a video link was tapped
 * in another app. The manifest must declare a VIEW/BROWSABLE intent-filter
 * for both http and https in one filter, so the tapped link reaches the
 * existing onSharedUrl path (fills the field, or waits pending while busy).
 */
class ViewIntentFilterTest {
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

    @Test fun viewBrowsableFilterCoversHttpAndHttps() {
        val blocks = Regex(
            "<intent-filter>(.*?)</intent-filter>", RegexOption.DOT_MATCHES_ALL,
        ).findAll(manifest()).map { it.groupValues[1] }.toList()
        val view = blocks.singleOrNull {
            it.contains("android.intent.action.VIEW")
        } ?: error("no VIEW intent-filter in manifest: $blocks")
        assertTrue(view.contains("android.intent.category.DEFAULT"))
        assertTrue(view.contains("android.intent.category.BROWSABLE"))
        assertTrue(view.contains("""android:scheme="http""""))
        assertTrue(view.contains("""android:scheme="https""""))
    }
}
