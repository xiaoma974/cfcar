package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidReleaseNotesTest {
    @Test fun sharedReleaseWithIosOnlyNotesDoesNotShowThemInAndroid() {
        assertEquals("", androidNotes(release("v1.0.7", "## CarWithin iOS 1.0.7\n- CarPlay")))
    }

    @Test fun sharedReleaseShowsJustTheAndroidSectionIncludingItsSubsections() {
        val android = "## Android\n- CarLife\n### 安装\n安装 APK"
        assertEquals(android, androidNotes(release("v1.0.7", "# 更新\n$android\n## iOS\n- CarPlay")))
    }

    @Test fun independentAndroidReleaseKeepsAllNotes() {
        val notes = "## 更新\n- CarLife\n## 安装\n安装 APK"
        assertEquals(notes, androidNotes(release("android-v1.0.7", notes)))
    }

    private fun release(tag: String, body: String) = AndroidUpdates.Release(tag, tag, body, "", null, true)
}
