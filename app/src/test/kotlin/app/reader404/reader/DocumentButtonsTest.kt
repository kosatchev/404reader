package app.reader404.reader

import android.content.Context
import app.reader404.library.PortableSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class DocumentButtonsTest {
    private fun preferences() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("panel-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }

    @Test fun defaultsMatchTheRequestedContentGroups() {
        val preferences = preferences()
        val expected = listOf(DocumentButtons.Action.BOOKMARK, DocumentButtons.Action.SOURCE,
            DocumentButtons.Action.FULLSCREEN, DocumentButtons.Action.FULLSCREEN, DocumentButtons.Action.SOURCE)
        DocumentButtons.Group.entries.zip(expected).forEach { (group, action) ->
            assertEquals(group.id, action.bit, DocumentButtons.read(preferences, group))
        }
        assertFalse(DocumentButtons.Group.IMAGES.actions.contains(DocumentButtons.Action.SOURCE))
        assertFalse(DocumentButtons.Group.MEDIA.actions.contains(DocumentButtons.Action.SOURCE))
    }

    @Test fun emptySelectionAndPortableProfilesPreserveIndependentGroupChoices() {
        val preferences = preferences()
        preferences.edit().putInt(DocumentButtons.Group.TEXT.key, 0)
            .putInt(DocumentButtons.Group.WEB.key, DocumentButtons.Action.LIGHT.bit).apply()
        val profile = PortableSettings.profile(preferences)
        val restored = RuntimeEnvironment.getApplication().getSharedPreferences("panel-restored", 0)
        PortableSettings.apply(restored, profile)
        assertEquals(0, DocumentButtons.read(restored, DocumentButtons.Group.TEXT))
        assertEquals(DocumentButtons.Action.LIGHT.bit, DocumentButtons.read(restored, DocumentButtons.Group.WEB))
        assertEquals(DocumentButtons.Action.SOURCE.bit, DocumentButtons.read(restored, DocumentButtons.Group.DOCUMENTS))
        preferences.edit().putInt(DocumentButtons.Group.IMAGES.key, -1).apply()
        assertEquals(0, DocumentButtons.read(preferences, DocumentButtons.Group.IMAGES) and DocumentButtons.Action.SOURCE.bit)
    }
}
