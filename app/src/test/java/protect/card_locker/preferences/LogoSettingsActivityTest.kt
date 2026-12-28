package protect.card_locker.preferences

import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import protect.card_locker.R
import protect.card_locker.cardlogo.BrandLogos
import protect.card_locker.cardlogo.LogoSuggestionActivity

@RunWith(RobolectricTestRunner::class)
class LogoSettingsActivityTest {
    @Test
    fun settingsOpensDedicatedLogoPageAndPreservesPreferenceValues() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = BrandLogos.preferences(ctx)
        prefs.edit().putBoolean(BrandLogos.ENABLED_KEY, true)
            .putBoolean(BrandLogos.WIKI_KEY, true)
            .putString(BrandLogos.SERVER_KEY, "https://nest.example.org").commit()
        val main = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val mainFragment = main.get().supportFragmentManager
                .findFragmentById(R.id.settings_container) as SettingsActivity.SettingsFragment
            val keys = listOf(BrandLogos.ENABLED_KEY, BrandLogos.WIKI_KEY, BrandLogos.SERVER_KEY,
                "nest_brand_logos_refresh", "nest_brand_logo_suggestion")
            keys.forEach { assertNull(mainFragment.findPreference<Preference>(it)) }
            val entry = requireNotNull(mainFragment.findPreference<Preference>("nest_brand_logo_settings"))
            entry.onPreferenceClickListener!!.onPreferenceClick(entry)
            val intent = shadowOf(main.get()).nextStartedActivity
            assertEquals(LogoSettingsActivity::class.java.name, intent.component?.className)
            val logo = Robolectric.buildActivity(LogoSettingsActivity::class.java, intent).setup()
            try {
                val fragment = logo.get().supportFragmentManager
                    .findFragmentById(R.id.settings_container) as LogoSettingsActivity.LogoSettingsFragment
                keys.forEach { assertNotNull(fragment.findPreference<Preference>(it)) }
                val automatic = requireNotNull(fragment.findPreference<SwitchPreferenceCompat>(BrandLogos.ENABLED_KEY))
                val wiki = requireNotNull(fragment.findPreference<SwitchPreferenceCompat>(BrandLogos.WIKI_KEY))
                assertTrue(automatic.isChecked)
                assertTrue(wiki.isChecked)
                assertEquals("https://nest.example.org", fragment.findPreference<Preference>(BrandLogos.SERVER_KEY)?.summary)
                automatic.isChecked = false
                assertFalse(BrandLogos.enabled(ctx))
                wiki.isChecked = false
                assertFalse(prefs.getBoolean(BrandLogos.WIKI_KEY, true))
                val suggest = requireNotNull(fragment.findPreference<Preference>("nest_brand_logo_suggestion"))
                suggest.onPreferenceClickListener!!.onPreferenceClick(suggest)
                assertEquals(LogoSuggestionActivity::class.java.name,
                    shadowOf(logo.get()).nextStartedActivity.component?.className)
            } finally { logo.pause().stop().destroy() }
        } finally {
            main.pause().stop().destroy()
            prefs.edit().remove(BrandLogos.ENABLED_KEY).remove(BrandLogos.WIKI_KEY)
                .remove(BrandLogos.SERVER_KEY).commit()
        }
    }
}
