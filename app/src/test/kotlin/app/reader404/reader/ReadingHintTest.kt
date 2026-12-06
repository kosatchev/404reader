package app.reader404.reader

import android.content.Context
import android.content.SharedPreferences
import app.reader404.library.PortableSettings
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class ReadingHintTest {
    private lateinit var prefs: SharedPreferences

    @Before fun setup() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("reading-hint-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test fun theUpperHintIsDisabledUntilExplicitlyEnabled() {
        assertFalse(ReadingHintOptions.read(prefs).enabled)
        assertEquals(setOf(HintField.CHAPTER, HintField.PAGE), ReadingHintOptions.read(prefs).fields)
    }

    @Test fun selectedFieldsHaveAStableOrderAndUnavailableMetadataIsOmitted() {
        val data = ReadingHint("Document.pdf", page = "12L/120", progress = "10%")
        assertEquals("Document.pdf · 12L/120 · 10%", data.text(HintField.entries.reversed().toSet()))
        assertEquals("", data.text(setOf(HintField.CHAPTER)))
        assertEquals("", data.text(emptySet()))
        assertEquals("12L/120", data.text(setOf(HintField.PAGE)))
    }

    @Test fun customizationSurvivesReopeningPreferencesAndAnEmptySelectionStaysEmpty() {
        val options = ReadingHintOptions(true, HintField.entries.toSet(), 3500, 20, 25, HintAlignment.RIGHT)
        options.save(prefs)
        assertEquals(options, ReadingHintOptions.read(prefs))
        options.copy(fields = emptySet()).save(prefs)
        assertTrue(ReadingHintOptions.read(prefs).fields.isEmpty())
    }

    @Test fun importedStyleValuesCannotExceedTheDisplayAndTimerLimits() {
        prefs.edit().putInt(ReadingHintOptions.DURATION, Int.MAX_VALUE)
            .putInt(ReadingHintOptions.TEXT_SIZE, -10).putInt(ReadingHintOptions.OPACITY, 900).apply()
        val options = ReadingHintOptions.read(prefs)
        assertEquals(10000, options.durationMs)
        assertEquals(10, options.textSize)
        assertEquals(100, options.backgroundOpacity)
    }

    @Test fun theSavedApplicationProfileCarriesHintContentTimingAndAppearance() {
        val options = ReadingHintOptions(true, setOf(HintField.FILE, HintField.PROGRESS), 2500, 18, 70, HintAlignment.LEFT)
        options.save(prefs)
        val profile = PortableSettings.profile(prefs)
        prefs.edit().clear().commit()
        PortableSettings.apply(prefs, profile)
        assertEquals(options, ReadingHintOptions.read(prefs))
    }
}
