package protect.card_locker.preferences

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import protect.card_locker.CatimaAppCompatActivity
import protect.card_locker.R
import protect.card_locker.Utils
import protect.card_locker.cardlogo.BrandLogos
import protect.card_locker.cardlogo.LogoSuggestionActivity
import protect.card_locker.databinding.SettingsActivityBinding

/** Keeps the complete logo catalogue configuration in one dedicated, local-preference screen. */
class LogoSettingsActivity : CatimaAppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = SettingsActivityBinding.inflate(layoutInflater)
        setTitle(R.string.nest_brand_logo_settings_title)
        setContentView(binding.root)
        Utils.applyWindowInsets(binding.root)
        setSupportActionBar(binding.toolbar)
        enableToolbarBackButton()

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_container, LogoSettingsFragment())
                .commit()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    class LogoSettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            // Default SharedPreferences are the same as the original settings screen.
            addPreferencesFromResource(R.xml.logo_preferences)
            setupBrandLogoPreferences()
            findPreference<Preference>("nest_brand_logo_suggestion")?.setOnPreferenceClickListener {
                startActivity(LogoSuggestionActivity.intent(requireContext()))
                true
            }
        }

        private fun setupBrandLogoPreferences() {
            val ctx = requireContext()
            val server = findPreference<Preference>(BrandLogos.SERVER_KEY) ?: return
            fun updateSummary() {
                server.summary = BrandLogos.serverOrigin(ctx) ?: getString(R.string.nest_brand_logo_server_unset)
                findPreference<SwitchPreferenceCompat>(BrandLogos.ENABLED_KEY)?.isChecked = BrandLogos.enabled(ctx)
            }
            updateSummary()
            server.setOnPreferenceClickListener {
                val input = EditText(ctx).apply {
                    isSingleLine = true
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                    setText(BrandLogos.suggestedOrigin(ctx))
                }
                val dialog = MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.nest_brand_logo_server)
                    .setMessage(R.string.nest_brand_logo_server_consent)
                    .setView(input)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.nest_brand_logo_disconnect) { _, _ ->
                        BrandLogos.setServerOrigin(ctx, "")
                        updateSummary()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (input.text.isNotBlank() && BrandLogos.setServerOrigin(ctx, input.text.toString())) {
                            updateSummary()
                            dialog.dismiss()
                        } else input.error = getString(R.string.nest_brand_logo_server_invalid)
                    }
                }
                dialog.show()
                true
            }
            findPreference<Preference>("nest_brand_logos_refresh")?.setOnPreferenceClickListener {
                if (BrandLogos.enabled(ctx) && BrandLogos.serverOrigin(ctx) != null) {
                    BrandLogos.refreshCatalog(ctx, true)
                    Toast.makeText(ctx, R.string.nest_brand_logo_searching, Toast.LENGTH_SHORT).show()
                } else Toast.makeText(ctx, R.string.nest_brand_logo_server_unset, Toast.LENGTH_SHORT).show()
                true
            }
        }

    }

    companion object {
        fun intent(context: Context) = Intent(context, LogoSettingsActivity::class.java)
    }
}
