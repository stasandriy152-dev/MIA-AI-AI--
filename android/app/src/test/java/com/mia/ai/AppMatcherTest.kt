package com.mia.ai

import com.mia.ai.phone.AppEntry
import com.mia.ai.phone.AppMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppMatcherTest {
    private val apps = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube Music", "com.google.android.apps.youtube.music"),
        AppEntry("Telegram", "org.telegram.messenger"),
        AppEntry("Камера", "com.sec.android.app.camera"),
        AppEntry("Instagram", "com.instagram.android"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("Viber", "com.viber.voip"),
    )

    private fun pick(q: String) = AppMatcher.best(q, apps)?.packageName

    @Test fun exactAndCase() = assertEquals("org.telegram.messenger", pick("telegram"))
    @Test fun ukrainianAlias() = assertEquals("com.google.android.youtube", pick("ютуб"))
    @Test fun prefersShortestOnTie() = assertEquals("com.google.android.youtube", pick("YouTube"))
    @Test fun specificApp() = assertEquals("com.google.android.apps.youtube.music", pick("YouTube Music"))
    @Test fun cyrillicLabel() = assertEquals("com.sec.android.app.camera", pick("камеру"))
    @Test fun transliteration() = assertEquals("com.viber.voip", pick("вайбер"))
    @Test fun typo() = assertEquals("com.instagram.android", pick("instagramm"))
    @Test fun unknown() = assertNull(pick("фотошоп"))
}
