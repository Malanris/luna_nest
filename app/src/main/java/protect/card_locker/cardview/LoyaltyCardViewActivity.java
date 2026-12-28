package protect.card_locker.cardview;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import protect.card_locker.cardlogo.BrandLogos;
import protect.card_locker.cardlogo.FamilyLogoOverrides;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.BlendModeColorFilterCompat;
import androidx.core.graphics.BlendModeCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import protect.card_locker.*;
import protect.card_locker.cardimageview.LoyaltyCardImageViewActivity;
import protect.card_locker.databinding.LoyaltyCardViewLayoutBinding;
import protect.card_locker.familyrecords.cards.FamilyCardBridge;
import protect.card_locker.familyrecords.cards.FamilyCardViewActivity;
import protect.card_locker.preferences.Settings;
import protect.card_locker.preferences.SettingsActivity;
import protect.card_locker.shared.ForegroundColorHelper;

public class LoyaltyCardViewActivity extends CatimaAppCompatActivity implements BarcodeImageWriterResultCallback {
    private LoyaltyCardViewLayoutBinding binding;
    private static final String TAG = "Catima";

    private Handler extendScreenOnHandler = null;

    private FamilyCardBridge familyCards;
    private FamilyCardBridge.Snapshot familySnapshot;
    private boolean deletingFamilyCard;
    private String pendingFamilyLogo;
    private final ActivityResultLauncher<String> familyLogoPicker =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                String key = pendingFamilyLogo;
                pendingFamilyLogo = null;
                if (uri == null || key == null) return;
                FamilyLogoOverrides.choose(this, key, uri, ok -> {
                    if (!ok && !isFinishing()) Toast.makeText(this, R.string.nest_brand_logo_custom_error, Toast.LENGTH_LONG).show();
                });
            });
    private boolean nestDisplayCounted;
    private static final String STATE_NEST_DISPLAY_COUNTED = "nest_display_counted";

    int loyaltyCardId;
    ArrayList<Integer> cardList;

    LoyaltyCard loyaltyCard;
    List<Group> loyaltyCardGroups;
    boolean rotationEnabled;
    SQLiteDatabase database;
    ImportURIHelper importURIHelper;
    Settings settings;

    String cardIdString;
    String barcodeIdString;
    CatimaBarcode format;
    Charset barcodeEncoding;
    private boolean nestShowingQr;
    private Boolean nestRestoredQr;
    private boolean nestUpdatingButtons;
    private Boolean nestManualBrightness;

    Bitmap frontImageBitmap;
    Bitmap backImageBitmap;

    boolean backgroundNeedsDarkIcons;
    boolean isFullscreen = false;
    ImageView barcodeRenderTarget;
    LoyaltyCardImageNavigator cardNavigator = new LoyaltyCardImageNavigator(new ArrayList<>(), 0);
    private LoyaltyCardMainImageRenderer mainImageRenderer;
    private final LoyaltyCardViewDialogs dialogs = new LoyaltyCardViewDialogs();
    // Used only to seed the first navigator after recreation, before card data has been reloaded.
    private Integer restoredImageIndex = null;

    public static final String STATE_IMAGEINDEX = "imageIndex";
    public static final String STATE_FULLSCREEN = "isFullscreen";

    public static final String BUNDLE_ID = "id";
    public static final String BUNDLE_CARDLIST = "cardList";
    public static final String BUNDLE_TRANSITION_RIGHT = "transition_right";

    private long initTime = System.currentTimeMillis();

    private final ListWidget listWidget = new ListWidget();

    private enum AdjacentCardDirection {
        PREVIOUS,
        NEXT
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (settings.useVolumeKeysForNavigation()) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                if (initTime < (System.currentTimeMillis() - 1000)) {
                    navigateToAdjacentCard(AdjacentCardDirection.PREVIOUS);
                }
                return true;
            } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (initTime < (System.currentTimeMillis() - 1000)) {
                    navigateToAdjacentCard(AdjacentCardDirection.NEXT);
                }
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    public void onMainImageTap() {
        // If we're in fullscreen, leave fullscreen
        if (isFullscreen) {
            setFullscreen(false);
            return;
        }

        LoyaltyCardImageType imageType = cardNavigator.getCurrent();

        // Fullscreen exists mainly to make barcodes easier to scan, not as a separate screen flow.
        if (imageType == LoyaltyCardImageType.BARCODE) {
            setFullscreen(true);

            return;
        }

        openImage(imageType);
    }

    private void openImage(LoyaltyCardImageType imageType) {
        switch (imageType) {
            case ICON:
                startImageActivity(ImageLocationType.icon);
                break;
            case IMAGE_FRONT:
                startImageActivity(ImageLocationType.front);
                break;
            case IMAGE_BACK:
                startImageActivity(ImageLocationType.back);
                break;
            default:
                Log.w(TAG, "openImage called with unsupported image type!");
        }
    }

    private void startImageActivity(ImageLocationType imageLocationType) {
        startActivity(LoyaltyCardImageViewActivity.createIntent(this, loyaltyCardId, imageLocationType));
    }

    @Override
    public void onBarcodeImageWriterResult(boolean success) {
        if (success) {
            recordNestDisplay();
        } else {
            // If barcode rendering fails, drop that slot so the user falls back to working content.
            cardNavigator.remove(LoyaltyCardImageType.BARCODE);

            setStateBasedOnImageTypes();

            // Call correct drawMainImage
            setFullscreen(isFullscreen);

            Toast.makeText(LoyaltyCardViewActivity.this, getString(R.string.wrongValueForBarcodeType), Toast.LENGTH_LONG).show();
        }
    }

    private void recordNestDisplay() {
        if (nestDisplayCounted || loyaltyCard == null || isFinishing() || isDestroyed()
                || !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                || cardNavigator.getCurrent() != LoyaltyCardImageType.BARCODE) return;
        long now = System.currentTimeMillis();
        if (familyCards != null) {
            if (familySnapshot == null) return;
            familyCards.recordDisplay(now);
        } else {
            DBHelper.recordNestCardDisplay(database, loyaltyCard.id, now);
            listWidget.updateAll(this);
        }
        nestDisplayCounted = true;
    }

    private void extractIntentFields(Intent intent) {
        final Bundle b = intent.getExtras();
        int id = b != null ? b.getInt(BUNDLE_ID) : 0;
        if (id != loyaltyCardId) nestDisplayCounted = false;
        loyaltyCardId = id;
        cardList = b != null ? b.getIntegerArrayList(BUNDLE_CARDLIST) : null;
        Log.d(TAG, "View activity: id=" + loyaltyCardId);
    }

    private void setScalerGuideline(int zoomLevel) {
        float scale = zoomLevel / 100f;

        if (format != null && format.isSquare()) {
            binding.scalerGuideline.setGuidelinePercent(0.75f * scale);
        } else {
            binding.scalerGuideline.setGuidelinePercent(0.5f * scale);
        }
    }

    private void setScalerWidthGuideline(int zoomLevelWidth) {
        float halfscale = zoomLevelWidth / 200f;

        binding.scalerEndwidthguideline.setGuidelinePercent(0.5f + halfscale);
        binding.scalerStartwidthguideline.setGuidelinePercent(0.5f - halfscale);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        extendScreenOnHandler = new Handler(Looper.getMainLooper());

        if (savedInstanceState == null) {
            Bundle incomingIntentExtras = getIntent().getExtras();

            if (incomingIntentExtras == null) {
                Toast.makeText(this, R.string.noCardExistsError, Toast.LENGTH_LONG).show();
                finish();
                return;
            }

            int transitionRight = incomingIntentExtras.getInt(BUNDLE_TRANSITION_RIGHT, -1);
            if (transitionRight == 1) {
                overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left);
            } else if (transitionRight == 0) {
                overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
            }
        }

        super.onCreate(savedInstanceState);
        binding = LoyaltyCardViewLayoutBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        Utils.applyWindowInsets(binding.getRoot());
        Toolbar toolbar = binding.toolbar;
        setSupportActionBar(toolbar);

        settings = new Settings(this);

        if (savedInstanceState != null) {
            restoredImageIndex = savedInstanceState.getInt(STATE_IMAGEINDEX, 0);
            if (savedInstanceState.containsKey("nest_showing_qr")) {
                nestRestoredQr = savedInstanceState.getBoolean("nest_showing_qr");
            }
            isFullscreen = savedInstanceState.getBoolean(STATE_FULLSCREEN);
            if (savedInstanceState.containsKey("nest_manual_brightness")) nestManualBrightness = savedInstanceState.getBoolean("nest_manual_brightness");
        }

        extractIntentFields(getIntent());
        if (savedInstanceState != null) {
            nestDisplayCounted = savedInstanceState.getBoolean(STATE_NEST_DISPLAY_COUNTED);
        }

        if (this instanceof FamilyCardViewActivity) {
            familyCards = new FamilyCardBridge(this);
            binding.container.setVisibility(View.INVISIBLE);
        } else {
            database = new DBHelper(this).getWritableDatabase();
        }
        importURIHelper = new ImportURIHelper(this);
        mainImageRenderer = new LoyaltyCardMainImageRenderer(this, this);

        binding.barcodeScaler.setOnSeekBarChangeListener(setOnSeekBarChangeListenerUnifiedFunction());
        binding.barcodeWidthscaler.setOnSeekBarChangeListener(setOnSeekBarChangeListenerUnifiedFunction());

        rotationEnabled = true;

        binding.fullscreenButtonMinimize.setOnClickListener(v -> setFullscreen(false));
        binding.nestCopyCode.setOnClickListener(v -> { if (isShowingCardIdDescription()) copyCardIdToClipboard(); });
        binding.nestBrightness.setOnClickListener(v -> {
            nestManualBrightness = !isBrightnessRaised();
            applyScreenBrightness(getWindow());
        });
        binding.nestCodeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || nestUpdatingButtons || loyaltyCard == null) return;
            selectNestCode(checkedId == R.id.nest_show_qr);
            restoredImageIndex = 0;
            cardNavigator = new LoyaltyCardImageNavigator(new ArrayList<>(), 0);
            refreshDisplayedCardMedia();
        });

        binding.fabEdit.setOnClickListener(v -> {
            if (familyCards != null) {
                if (familySnapshot != null && !deletingFamilyCard) familyCards.edit(familySnapshot);
                return;
            }
            Intent intent = new Intent(getApplicationContext(), LoyaltyCardEditActivity.class);
            Bundle bundle = new Bundle();
            bundle.putInt(LoyaltyCardEditActivity.BUNDLE_ID, loyaltyCardId);
            bundle.putBoolean(LoyaltyCardEditActivity.BUNDLE_UPDATE, true);
            intent.putExtras(bundle);
            startActivity(intent);
        });
        binding.fabEdit.bringToFront();

        binding.bottomAppBarInfoButton.setOnClickListener(view ->
                dialogs.showInfoDialog(this, loyaltyCard, loyaltyCardGroups)
        );
        binding.bottomAppBarPreviousButton.setOnClickListener(view ->
                navigateToAdjacentCard(AdjacentCardDirection.PREVIOUS)
        );
        binding.bottomAppBarNextButton.setOnClickListener(view ->
                navigateToAdjacentCard(AdjacentCardDirection.NEXT)
        );
        binding.bottomAppBarUpdateBalanceButton.setOnClickListener(view ->
                dialogs.showBalanceUpdateDialog(this, loyaltyCard, newBalance -> {
                    DBHelper.updateLoyaltyCardBalance(database, LoyaltyCardViewActivity.this, loyaltyCardId, newBalance);
                    onResume();
                })
        );

        binding.iconContainer.setOnClickListener(view -> {
            if (familyLogoBitmap() != null) {
                chooseCustomLogo();
            } else if (loyaltyCard.getImageThumbnail(this) != null) {
                openImage(LoyaltyCardImageType.ICON);
            } else if (BrandLogos.cachedBitmap(this, loyaltyCard.store) != null) {
                showBrandLogoSource();
            } else {
                Toast.makeText(LoyaltyCardViewActivity.this, R.string.icon_header_click_text, Toast.LENGTH_LONG).show();
            }
        });
        binding.iconContainer.setOnLongClickListener(view -> {
            if (familyCards != null) return false;
            Intent intent = new Intent(getApplicationContext(), LoyaltyCardEditActivity.class);
            Bundle bundle = new Bundle();
            bundle.putInt(LoyaltyCardEditActivity.BUNDLE_ID, loyaltyCardId);
            bundle.putBoolean(LoyaltyCardEditActivity.BUNDLE_UPDATE, true);
            bundle.putBoolean(LoyaltyCardEditActivity.BUNDLE_OPEN_SET_ICON_MENU, true);
            intent.putExtras(bundle);
            startActivity(intent);
            finish();

            return true;
        });

        binding.mainImage.setOnClickListener(view -> onMainImageTap());
        // This shortcut started as a TalkBack aid, but it is still useful as a quick way to cycle images.
        binding.mainImage.setOnLongClickListener(view -> {
            setMainImage(true, true);
            return true;
        });
        binding.fullscreenImage.setOnClickListener(view -> onMainImageTap());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isFullscreen) {
                    setFullscreen(false);
                } else {
                    finish();
                }
            }
        });
    }

    private SeekBar.OnSeekBarChangeListener setOnSeekBarChangeListenerUnifiedFunction() {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) {
                    Log.d(TAG, "non user triggered onProgressChanged, ignoring, progress is " + progress);
                    return;
                }
                Log.d(TAG, "Progress is " + progress);
                if (seekBar.getId() == binding.barcodeScaler.getId()) {
                    Log.d(TAG, "Max is " + binding.barcodeScaler.getMax());
                    float scale = (float) progress / (float) binding.barcodeScaler.getMax();
                    Log.d(TAG, "Scaling to " + scale);
                }
                else {
                    Log.d(TAG, "Max is " + binding.barcodeWidthscaler.getMax());
                    float scale = (float) progress / (float) binding.barcodeWidthscaler.getMax();
                    Log.d(TAG, "Scaling to " + scale);
                }
                if (seekBar.getId() == binding.barcodeScaler.getId()) {
                    loyaltyCard.zoomLevel = progress;
                    setScalerGuideline(loyaltyCard.zoomLevel);
                }
                else {
                    loyaltyCard.zoomLevelWidth = progress;
                    setScalerWidthGuideline(loyaltyCard.zoomLevelWidth);
                }

                if (familyCards == null) {
                    DBHelper.updateLoyaltyCardZoomLevel(database, loyaltyCardId, loyaltyCard.zoomLevel, loyaltyCard.zoomLevelWidth);
                }
                renderCurrentMainImage(true);
            }
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        };
    }

    private boolean hasBalance(LoyaltyCard loyaltyCard) {
        return !loyaltyCard.balance.equals(new BigDecimal(0));
    }

    private void setBottomAppBarButtonState() {
        if (!loyaltyCard.note.isEmpty() || !loyaltyCardGroups.isEmpty() || hasBalance(loyaltyCard) || loyaltyCard.validFrom != null || loyaltyCard.expiry != null) {
            binding.bottomAppBarInfoButton.setVisibility(View.VISIBLE);
        } else {
            binding.bottomAppBarInfoButton.setVisibility(View.GONE);
        }

        if (cardList == null || cardList.size() == 1) {
            binding.bottomAppBarPreviousButton.setVisibility(View.GONE);
            binding.bottomAppBarNextButton.setVisibility(View.GONE);
        } else {
            binding.bottomAppBarPreviousButton.setVisibility(View.VISIBLE);
            binding.bottomAppBarNextButton.setVisibility(View.VISIBLE);
        }

        binding.bottomAppBarUpdateBalanceButton.setVisibility(hasBalance(loyaltyCard) ? View.VISIBLE : View.GONE);
    }

    private void navigateToAdjacentCard(AdjacentCardDirection direction) {
        if (cardList == null || cardList.size() == 1) {
            return;
        }

        boolean next = direction == AdjacentCardDirection.NEXT;
        // If we're in RTL layout, we want the "left" button to be "next" instead of "previous"
        // So we swap next around
        boolean transitionRight = next;
        if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
            next = !next;
        }

        int cardListPosition = cardList.indexOf(loyaltyCardId);

        if (next) {
            if (cardListPosition == cardList.size() - 1) {
                cardListPosition = 0;
            } else {
                cardListPosition = cardListPosition + 1;
            }
        } else {
            if (cardListPosition == 0) {
                cardListPosition = cardList.size() - 1;
            } else {
                cardListPosition = cardListPosition - 1;
            }
        }

        loyaltyCardId = cardList.get(cardListPosition);

        // Restart activity with new card id and index
        Intent intent = getIntent();
        Bundle b = intent.getExtras();
        b.putInt(BUNDLE_ID, loyaltyCardId);
        b.putInt(BUNDLE_TRANSITION_RIGHT, transitionRight ? 1 : 0);
        intent.putExtras(b);
        intent.setFlags(intent.getFlags() | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
    }

    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        Log.i(TAG, "Received new intent");
        extractIntentFields(intent);
    }

    @Override
    public void onSaveInstanceState(Bundle savedInstanceState) {
        savedInstanceState.putInt(STATE_IMAGEINDEX, cardNavigator.getCurrentIndex());
        savedInstanceState.putBoolean(STATE_NEST_DISPLAY_COUNTED, nestDisplayCounted);
        savedInstanceState.putBoolean("nest_showing_qr", nestShowingQr);
        savedInstanceState.putBoolean(STATE_FULLSCREEN, isFullscreen);
        if (nestManualBrightness != null) savedInstanceState.putBoolean("nest_manual_brightness", nestManualBrightness);
        super.onSaveInstanceState(savedInstanceState);
    }

    @Override
    protected void onResume() {
        activityOverridesNavBarColor = true;
        super.onResume();
        BrandLogos.preferences(this).registerOnSharedPreferenceChangeListener(brandLogoListener);

        Log.i(TAG, "To view card: " + loyaltyCardId);

        Window window = getWindow();
        applyWindowPreferences(window);
        configurePausedNfc(settings.getDisableNfcWhileViewingCard());

        if (familyCards != null) {
            if (familySnapshot != null) nestRestoredQr = nestShowingQr;
            familySnapshot = null;
            invalidateOptionsMenu();
            familyCards.load(snapshot -> {
                if (snapshot == null) {
                    Toast.makeText(this, R.string.nest_family_card_unavailable, Toast.LENGTH_LONG).show();
                    finish();
                    return;
                }
                familySnapshot = snapshot;
                loyaltyCard = snapshot.getCard();
                displayCurrentCard(window);
                invalidateOptionsMenu();
            });
            return;
        }

        if (!loadCurrentCardFromDatabase()) {
            finish();
            return;
        }

        displayCurrentCard(window);
        DBHelper.updateLoyaltyCardLastUsed(database, loyaltyCard.id);
        invalidateOptionsMenu();
        ShortcutHelper.updateShortcuts(this);
        listWidget.updateAll(LoyaltyCardViewActivity.this);
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener brandLogoListener = (preferences, key) -> {
        if (BrandLogos.REVISION_KEY.equals(key) || BrandLogos.ENABLED_KEY.equals(key) || BrandLogos.SERVER_KEY.equals(key) || BrandLogos.WIKI_KEY.equals(key)) {
            runOnUiThread(() -> {
                if (loyaltyCard == null || isFinishing() || binding == null) return;
                showHideElementsForScreenSize();
                applyCardStyling(getWindow());
                invalidateOptionsMenu();
            });
        }
    };

    private void displayCurrentCard(Window window) {
        if (loyaltyCard.getImageThumbnail(this) == null)
            BrandLogos.fetchIfEnabled(this, loyaltyCard.store, false);
        populateStateFromCurrentCard();
        showHideElementsForScreenSize();
        bindCardIdDescriptionInteractions();
        applyCardStyling(window);
        refreshDisplayedCardMedia();
    }

    @Override
    protected void onPause() {
        BrandLogos.preferences(this).unregisterOnSharedPreferenceChangeListener(brandLogoListener);
        // Some devices have broken NFC, which will cause a crash if reader mode is enabled
        // So ensure we disable it explicitly before letting Android "save" the NFC state
        configurePausedNfc(false);

        // When Catima leaves foreground, kill the delayed screen off timer
        // This should never be null as it is created in onCreate, but this makes lint happier
        if (extendScreenOnHandler != null) {
            extendScreenOnHandler.removeCallbacksAndMessages(null);
        }

        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (mainImageRenderer != null) mainImageRenderer.close();
        if (database != null && database.isOpen()) {
            database.close();
        }
        super.onDestroy();
    }

    private void applyWindowPreferences(Window window) {
        if (window == null) {
            return;
        }

        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        WindowManager.LayoutParams attributes = window.getAttributes();

        // Brightening the screen improves scan reliability when the barcode is displayed on-device.
        attributes.screenBrightness = isBrightnessRaised() ? 1F : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;

        // Extend screen timeout by 5 minutes
        // This ensures the screen stays on for at least 5 minutes (to be precise: 5 minutes + user configured screen timeout)
        // This prevents the screen from staying on forever while hopefully giving any user sufficient time to show the code to a worker or scan it
        if (settings.getKeepScreenOn()) {
            Log.d(TAG, "KeepScreenOn enabled, setting flag");
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            extendScreenOnHandler.postDelayed(() -> {
                Log.d(TAG, "5 minutes passed, removing keep on flag");
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }, 1000 * 60 * 5);
        }

        // Some users scan cards directly from the lock screen, so keep the historical unlock behavior.
        if (familyCards == null && settings.getDisableLockscreenWhileViewingCard()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true);
            } else {
                showWhenLockedSdkLessThan27(window);
            }
        }

        window.setAttributes(attributes);
        updateBrightnessButton();
    }

    private boolean isBrightnessRaised() {
        return nestManualBrightness != null ? nestManualBrightness : settings.useMaxBrightnessDisplayingBarcode();
    }

    private void updateBrightnessButton() {
        if (binding != null) binding.nestBrightness.setText(
                isBrightnessRaised() ? R.string.nest_card_restore_brightness : R.string.nest_card_brighten);
    }

    private void applyScreenBrightness(Window window) {
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.screenBrightness = isBrightnessRaised() ? 1F : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        window.setAttributes(attributes);
        updateBrightnessButton();
    }

    private void configurePausedNfc(boolean pause) {
        // Pause NFC to prevent NFC payments from triggering while showing a barcode
        NfcAdapter nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        if (nfcAdapter == null) {
            return;
        }

        if (pause) {
            try {
                nfcAdapter.enableReaderMode(this, tag -> {
                    Snackbar snackbar = Snackbar.make(binding.container, R.string.nfc_blocked_while_viewing_card, Snackbar.LENGTH_LONG)
                            .setAnchorView(binding.fabEdit)
                            .setAction(R.string.change_settings, view -> {
                                // Open settings activity
                                Intent intent = new Intent(getApplicationContext(), SettingsActivity.class);
                                startActivity(intent);
                            });
                    snackbar.show();
                }, NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B
                        | NfcAdapter.FLAG_READER_NFC_F | NfcAdapter.FLAG_READER_NFC_V
                        | NfcAdapter.FLAG_READER_NFC_BARCODE
                        | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
                        | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null);
            } catch (Exception e) {
                // For some unknown reason, this can throw a DeadObjectException.
                // Mostly got reports from FOSS users, which implies it may be more common with custom ROMs? Uncertain.
                Toast.makeText(this, R.string.nfc_block_system_error, Toast.LENGTH_SHORT).show();
                Log.e(TAG, "Failed to pause NFC: " + e);
                e.printStackTrace();
            }
        } else {
            nfcAdapter.disableReaderMode(this);
        }
    }

    private boolean loadCurrentCardFromDatabase() {
        loyaltyCard = DBHelper.getLoyaltyCard(this, database, loyaltyCardId);
        if (loyaltyCard != null) {
            return true;
        }

        Log.w(TAG, "Could not lookup loyalty card " + loyaltyCardId);
        Toast.makeText(this, R.string.noCardExistsError, Toast.LENGTH_LONG).show();
        return false;
    }

    private void populateStateFromCurrentCard() {
        setTitle(loyaltyCard.store);
        loyaltyCardGroups = familyCards == null ? DBHelper.getLoyaltyCardGroups(database, loyaltyCardId) : java.util.Collections.emptyList();
        boolean prefersQr = nestRestoredQr != null ? nestRestoredQr : loyaltyCard.nestQrFirst;
        nestRestoredQr = null;
        selectNestCode(prefersQr);
        binding.mainImageDescription.setText(loyaltyCard.cardId);
    }

    private void selectNestCode(boolean prefersQr) {
        String qr = loyaltyCard.qrValue();
        boolean both = loyaltyCard.hasSeparateBarcode() && qr != null;
        nestShowingQr = qr != null && (prefersQr || !loyaltyCard.hasSeparateBarcode());
        cardIdString = loyaltyCard.cardId;
        if (nestShowingQr) {
            format = CatimaBarcode.fromBarcode(com.google.zxing.BarcodeFormat.QR_CODE);
            barcodeIdString = qr;
            barcodeEncoding = familySnapshot != null ? familySnapshot.getQrEncoding()
                    : loyaltyCard.nestQr == null && loyaltyCard.hasLegacyQr()
                        ? loyaltyCard.barcodeEncoding : java.nio.charset.StandardCharsets.UTF_8;
        } else {
            format = loyaltyCard.barcodeType;
            barcodeIdString = loyaltyCard.barcodeId;
            barcodeEncoding = loyaltyCard.barcodeEncoding;
        }
        nestUpdatingButtons = true;
        binding.nestCodeToggle.setVisibility(both ? View.VISIBLE : View.GONE);
        binding.nestCodeToggle.check(nestShowingQr ? R.id.nest_show_qr : R.id.nest_show_barcode);
        nestUpdatingButtons = false;
    }

    private void bindCardIdDescriptionInteractions() {
        binding.mainImageDescription.setOnClickListener(v -> {
            // Only the barcode/card-id state exposes the full value and copy action.
            if (!isShowingCardIdDescription()) {
                return;
            }

            TextView cardIdView = new TextView(LoyaltyCardViewActivity.this);
            cardIdView.setTypeface(android.graphics.Typeface.MONOSPACE); // Codes are opaque values, not links.
            cardIdView.setText(binding.mainImageDescription.getText());
            cardIdView.setTextIsSelectable(true);
            int contentPadding = getResources().getDimensionPixelSize(R.dimen.alert_dialog_content_padding);
            cardIdView.setPadding(contentPadding, contentPadding / 2, contentPadding, 0);

            AlertDialog.Builder builder = new MaterialAlertDialogBuilder(LoyaltyCardViewActivity.this);
            builder.setTitle(valueLabel());
            android.widget.ScrollView scroll = new android.widget.ScrollView(LoyaltyCardViewActivity.this);
            scroll.addView(cardIdView);
            builder.setView(scroll);
            builder.setPositiveButton(android.R.string.ok, (dialog, which) -> dialog.dismiss());
            builder.setNeutralButton(R.string.copy_value, (dialog, which) -> copyCardIdToClipboard());
            AlertDialog dialog = builder.create();
            dialog.show();
        });
        binding.mainImageDescription.setOnLongClickListener(view -> {
            if (!isShowingCardIdDescription()) {
                return false;
            }

            copyCardIdToClipboard();
            return true;
        });
    }

    private void applyCardStyling(Window window) {
        boolean dark = Utils.isDarkModeEnabled(this);
        int darkenedColor = getColor(dark ? R.color.md_theme_dark_surface : R.color.md_theme_light_surface);
        binding.barcodeScaler.setProgressTintList(ColorStateList.valueOf(darkenedColor));
        binding.barcodeScaler.setThumbTintList(ColorStateList.valueOf(darkenedColor));
        binding.barcodeWidthscaler.setProgressTintList(ColorStateList.valueOf(darkenedColor));
        binding.barcodeWidthscaler.setThumbTintList(ColorStateList.valueOf(darkenedColor));

        // Set bottomAppBar and system navigation bar color
        binding.bottomAppBar.setBackgroundColor(darkenedColor);
        Utils.setNavigationBarColor(null, window, darkenedColor, ForegroundColorHelper.Companion.needsDarkForeground(darkenedColor));

        final int accentColor = com.google.android.material.color.MaterialColors.getColor(binding.fabEdit,
                androidx.appcompat.R.attr.colorPrimary);
        int complementaryColor = accentColor;
        binding.fabEdit.setBackgroundTintList(ColorStateList.valueOf(complementaryColor));
        Drawable editButtonIcon = binding.fabEdit.getDrawable();
        editButtonIcon.mutate();
        editButtonIcon.setTint(ForegroundColorHelper.Companion.needsDarkForeground(complementaryColor) ? Color.BLACK : Color.WHITE);
        binding.fabEdit.setImageDrawable(editButtonIcon);

        Bitmap icon = familyLogoBitmap();
        boolean automatic = icon != null;
        if (icon == null) icon = loyaltyCard.getImageThumbnail(this);
        if (icon == null) {
            icon = BrandLogos.cachedBitmap(this, loyaltyCard.store);
            automatic = icon != null;
        }
        Utils.setIconOrTextWithBackground(this, loyaltyCard, icon, binding.iconImage, binding.iconText, 1);
        if (automatic) binding.iconImage.setScaleType(ImageView.ScaleType.FIT_CENTER);

        // Merchant identity is separate from the white, high-contrast scanner area.
        final int brand = Utils.getHeaderColor(this, loyaltyCard);
        binding.nestBrandFooter.setBackgroundColor(brand);
        binding.nestCardMerchant.setText(loyaltyCard.store);
        binding.nestCardMerchant.setTextColor(
                ForegroundColorHelper.Companion.needsDarkForeground(brand) ? Color.BLACK : Color.WHITE);
        binding.iconContainer.setVisibility(icon == null ? View.GONE : View.VISIBLE);

        // If the background is very bright, we should use dark icons
        backgroundNeedsDarkIcons = !dark;

        fixBottomAppBarImageButtonColor(binding.bottomAppBarInfoButton);
        fixBottomAppBarImageButtonColor(binding.bottomAppBarPreviousButton);
        fixBottomAppBarImageButtonColor(binding.bottomAppBarNextButton);
        fixBottomAppBarImageButtonColor(binding.bottomAppBarUpdateBalanceButton);
        setBottomAppBarButtonState();
    }

    private void refreshDisplayedCardMedia() {
        cardNavigator = createCardNavigator(isBarcodeSupported());
        setStateBasedOnImageTypes();
        // Call correct drawMainImage
        setFullscreen(isFullscreen);
    }

    private boolean isBarcodeSupported() {
        if (format == null) {
            return false;
        }

        if (format.isSupported()) {
            return true;
        }

        Toast.makeText(this, getString(R.string.unsupportedBarcodeType), Toast.LENGTH_LONG).show();
        return false;
    }

    private void setStateBasedOnImageTypes() {
        updateMainImageUiState();
    }

    private LoyaltyCardImageNavigator createCardNavigator(boolean isBarcodeSupported) {
        List<LoyaltyCardImageType> availableImageTypes = new ArrayList<>();

        if (isBarcodeSupported) {
            availableImageTypes.add(LoyaltyCardImageType.BARCODE);
        }

        frontImageBitmap = loyaltyCard.getImageFront(this);
        if (frontImageBitmap != null) {
            availableImageTypes.add(LoyaltyCardImageType.IMAGE_FRONT);
        }

        backImageBitmap = loyaltyCard.getImageBack(this);
        if (backImageBitmap != null) {
            availableImageTypes.add(LoyaltyCardImageType.IMAGE_BACK);
        }

        // Card edits may remove barcode/front/back images, so keep the previously selected index in range.
        int initialIndex = cardNavigator.isEmpty()
                ? (restoredImageIndex != null ? restoredImageIndex : 0)
                : cardNavigator.getCurrentIndex();
        LoyaltyCardImageNavigator navigator =
                new LoyaltyCardImageNavigator(availableImageTypes, initialIndex);
        restoredImageIndex = null;
        return navigator;
    }

    private void renderCurrentMainImage(boolean waitForResize) {
        mainImageRenderer.renderCurrent(
                cardNavigator.getCurrent(),
                frontImageBitmap,
                backImageBitmap,
                format,
                barcodeEncoding,
                cardIdString,
                barcodeIdString,
                barcodeRenderTarget,
                binding.mainImageDescription,
                binding.mainCardView,
                isFullscreen,
                waitForResize
        );
    }

    private void syncFullscreenScalers() {
        binding.barcodeScaler.setProgress(loyaltyCard.zoomLevel);
        setScalerGuideline(loyaltyCard.zoomLevel);
        binding.barcodeWidthscaler.setProgress(loyaltyCard.zoomLevelWidth);
        setScalerWidthGuideline(loyaltyCard.zoomLevelWidth);
    }

    @SuppressWarnings("deprecation")
    private void showWhenLockedSdkLessThan27(Window window) {
        // Pre-O_MR1 devices still need the legacy window flags because setShowWhenLocked(true) is unavailable.
        window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD |
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
    }

    private void fixBottomAppBarImageButtonColor(ImageButton imageButton) {
        imageButton.setColorFilter(BlendModeColorFilterCompat.createBlendModeColorFilterCompat(backgroundNeedsDarkIcons ? Color.BLACK : Color.WHITE, BlendModeCompat.SRC_ATOP));
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.card_view_menu, menu);

        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        super.onPrepareOptionsMenu(menu);
        boolean logoAction = loyaltyCard != null && BrandLogos.enabled(this)
                && loyaltyCard.getImageThumbnail(this) == null;
        boolean customAction = loyaltyCard != null && (familyCards == null || familySnapshot != null);
        menu.findItem(R.id.nest_brand_logo_custom).setVisible(customAction);
        menu.findItem(R.id.nest_brand_logo_action).setVisible(logoAction);

        if (familyCards != null) {
            boolean writable = familySnapshot != null && familySnapshot.getEditable() && !deletingFamilyCard;
            menu.findItem(R.id.action_share).setVisible(false);
            menu.findItem(R.id.action_star_unstar).setVisible(false);
            menu.findItem(R.id.action_overflow).setVisible(writable || logoAction || customAction);
            menu.findItem(R.id.nest_edit_card_action).setVisible(writable);
            menu.findItem(R.id.action_delete).setVisible(writable);
            menu.findItem(R.id.action_archive).setVisible(false);
            menu.findItem(R.id.action_unarchive).setVisible(false);
            menu.findItem(R.id.action_duplicate).setVisible(false);
            return true;
        }

        if (loyaltyCard != null) {
            if (loyaltyCard.starStatus == 1) {
                menu.findItem(R.id.action_star_unstar).setIcon(R.drawable.ic_starred);
                menu.findItem(R.id.action_star_unstar).setTitle(R.string.unstar);
            } else {
                menu.findItem(R.id.action_star_unstar).setIcon(R.drawable.ic_unstarred);
                menu.findItem(R.id.action_star_unstar).setTitle(R.string.star);
            }

            if (loyaltyCard.archiveStatus != 0) {
                menu.findItem(R.id.action_unarchive).setVisible(true);
                menu.findItem(R.id.action_archive).setVisible(false);
            } else {
                menu.findItem(R.id.action_unarchive).setVisible(false);
                menu.findItem(R.id.action_archive).setVisible(true);
            }
        }

        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.nest_brand_logo_custom && loyaltyCard != null) {
            chooseCustomLogo();
            return true;
        }
        if (id == R.id.nest_brand_logo_action && loyaltyCard != null && BrandLogos.enabled(this)) {
            showBrandLogoSource();
            return true;
        }

        if (familyCards != null && id != android.R.id.home) {
            if (id == R.id.nest_edit_card_action) {
                binding.fabEdit.performClick();
                return true;
            }
            if (id == R.id.action_delete && familySnapshot != null && familySnapshot.getEditable() && !deletingFamilyCard) {
                FamilyCardBridge.Snapshot selected = familySnapshot;
                new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shared_cards_delete)
                    .setMessage(R.string.nest_family_card_delete_notice)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.confirm, (dialog, which) -> {
                        if (deletingFamilyCard) return;
                        deletingFamilyCard = true;
                        invalidateOptionsMenu();
                        familyCards.delete(selected, ok -> {
                            deletingFamilyCard = false;
                            if (ok) finish();
                            else {
                                Toast.makeText(this, R.string.shared_cards_error, Toast.LENGTH_LONG).show();
                                invalidateOptionsMenu();
                            }
                        });
                    }).show();
                return true;
            }
            return super.onOptionsItemSelected(item);
        }

        if (id == android.R.id.home) {
            finish();
        } else if (id == R.id.nest_edit_card_action) {
            binding.fabEdit.performClick();
            return true;
        } else if (id == R.id.action_share) {
            try {
                importURIHelper.startShareIntent(Arrays.asList(loyaltyCard));
            } catch (UnsupportedEncodingException e) {
                Toast.makeText(LoyaltyCardViewActivity.this, R.string.failedGeneratingShareURL, Toast.LENGTH_LONG).show();
                e.printStackTrace();
            }

            return true;
        } else if (id == R.id.action_duplicate) {
            Intent intent = new Intent(getApplicationContext(), LoyaltyCardEditActivity.class);
            Bundle bundle = new Bundle();
            bundle.putInt(LoyaltyCardEditActivity.BUNDLE_ID, loyaltyCardId);
            bundle.putBoolean(LoyaltyCardEditActivity.BUNDLE_DUPLICATE_ID, true);
            intent.putExtras(bundle);
            startActivity(intent);

            return true;
        } else if (id == R.id.action_star_unstar) {
            DBHelper.updateLoyaltyCardStarStatus(database, this, loyaltyCardId, loyaltyCard.starStatus == 0 ? 1 : 0);

            listWidget.updateAll(LoyaltyCardViewActivity.this);

            // Re-init loyaltyCard with new data from DB
            onResume();
            invalidateOptionsMenu();

            return true;
        } else if (id == R.id.action_archive) {
            DBHelper.updateLoyaltyCardArchiveStatus(database, this, loyaltyCardId, 1);
            Toast.makeText(LoyaltyCardViewActivity.this, R.string.archived, Toast.LENGTH_LONG).show();

            listWidget.updateAll(LoyaltyCardViewActivity.this);

            // Re-init loyaltyCard with new data from DB
            onResume();
            invalidateOptionsMenu();

            return true;
        } else if (id == R.id.action_unarchive) {
            DBHelper.updateLoyaltyCardArchiveStatus(database, this, loyaltyCardId, 0);
            Toast.makeText(LoyaltyCardViewActivity.this, R.string.unarchived, Toast.LENGTH_LONG).show();

            // Re-init loyaltyCard with new data from DB
            onResume();
            invalidateOptionsMenu();

            return true;
        } else if (id == R.id.action_delete) {
            AlertDialog.Builder builder = new MaterialAlertDialogBuilder(this);
            builder.setTitle(R.string.deleteTitle);
            builder.setMessage(R.string.deleteConfirmation);
            builder.setPositiveButton(R.string.confirm, (dialog, which) -> {
                Log.e(TAG, "Deleting card: " + loyaltyCardId);

                DBHelper.deleteLoyaltyCard(database, LoyaltyCardViewActivity.this, loyaltyCardId);

                ShortcutHelper.updateShortcuts(LoyaltyCardViewActivity.this);
                listWidget.updateAll(LoyaltyCardViewActivity.this);

                finish();
                dialog.dismiss();
            });
            builder.setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss());
            AlertDialog dialog = builder.create();
            dialog.show();

            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    private Bitmap familyLogoBitmap() {
        return familyCards != null && familySnapshot != null
                ? FamilyLogoOverrides.bitmap(this, familyCards.localIconKey()) : null;
    }

    private void chooseCustomLogo() {
        if (familyCards == null) {
            // Reuse the established personal card thumbnail editor. Other photo/code fields are unchanged.
            Intent intent = new Intent(getApplicationContext(), LoyaltyCardEditActivity.class);
            intent.putExtra(LoyaltyCardEditActivity.BUNDLE_ID, loyaltyCardId);
            intent.putExtra(LoyaltyCardEditActivity.BUNDLE_UPDATE, true);
            intent.putExtra(LoyaltyCardEditActivity.BUNDLE_OPEN_SET_ICON_MENU, true);
            startActivity(intent);
            finish();
            return;
        }
        if (familySnapshot == null || familyCards.localIconKey() == null) return;
        String key = familyCards.localIconKey();
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.nest_brand_logo_custom)
                .setMessage(R.string.nest_brand_logo_custom_family)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.nest_brand_logo_choose_image, (d, w) -> {
                    pendingFamilyLogo = key;
                    familyLogoPicker.launch("image/*");
                });
        if (FamilyLogoOverrides.bitmap(this, key) != null) {
            dialog.setNeutralButton(R.string.nest_brand_logo_remove_custom,
                    (d, w) -> FamilyLogoOverrides.remove(this, key));
        }
        dialog.show();
    }

    private void showBrandLogoSource() {
        String store = loyaltyCard.store;
        String page = BrandLogos.sourcePage(this, store);
        String license = BrandLogos.sourceLicense(this, store);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.nest_brand_logo_action)
                .setNegativeButton(android.R.string.cancel, null);
        if (page != null && license != null) {
            String attribution = BrandLogos.sourceAttribution(this, store);
            String details = attribution == null ? getString(R.string.nest_brand_logo_source, license, page)
                    : getString(R.string.nest_brand_logo_server_source, license, attribution, page);
            if (BrandLogos.sourceIsOperatorProvided(this, store))
                details = getString(R.string.nest_brand_logo_operator_provided, attribution);
            else if (BrandLogos.sourceIsGeneric(this, store))
                details = getString(R.string.nest_brand_logo_generic) + "\n" + details;
            dialog.setMessage(details);
            if (!page.isEmpty()) dialog.setPositiveButton(R.string.nest_brand_logo_open_source, (d, which) -> {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(page)));
                        } catch (android.content.ActivityNotFoundException ignored) {}
                    });
        } else {
            dialog.setMessage(R.string.nest_brand_logo_unavailable)
                    .setPositiveButton(R.string.nest_brand_logo_retry, (d, which) -> {
                        BrandLogos.fetchIfEnabled(this, store, true);
                        Toast.makeText(this, R.string.nest_brand_logo_searching, Toast.LENGTH_SHORT).show();
                    });
        }
        dialog.show();
    }

    private void showHideElementsForScreenSize() {
        // The scrollable, width-capped card keeps the brand visible on foldables and
        // small/landscape windows without consuming the scanner area.
        enableToolbarBackButton();
    }

    private void setMainImage(boolean next, boolean overflow) {
        boolean moved = next ? cardNavigator.moveNext(overflow) : cardNavigator.movePrevious();
        if (!moved) {
            return;
        }

        updateMainImageUiState();
        renderCurrentMainImage(true);
    }

    private boolean isShowingCardIdDescription() {
        return cardNavigator.isEmpty() || cardNavigator.getCurrent() == LoyaltyCardImageType.BARCODE;
    }

    private int valueLabel() {
        return cardNavigator.getCurrent() == LoyaltyCardImageType.BARCODE
                ? (nestShowingQr ? R.string.nest_card_qr_value : R.string.nest_card_barcode_value)
                : R.string.cardId;
    }

    private void updateMainImageUiState() {
        updateMainImagePreviousNextButtons();
        updateMainImageAccessibility();
        boolean code = cardNavigator.getCurrent() == LoyaltyCardImageType.BARCODE;
        boolean value = isShowingCardIdDescription();
        final ViewGroup.LayoutParams dimensions = binding.mainImage.getLayoutParams();
        final Configuration configuration = getResources().getConfiguration();
        // A rectangular PDF417 should be drawn in a wide viewport; square symbols
        // need enough height, but should not force the rest of the viewer offscreen.
        int maxPreviewWidth = Math.min(520, Math.max(100, configuration.screenWidthDp - 72));
        int heightDp = code && format != null && format.isSquare()
                ? Math.min(300, maxPreviewWidth)
                : Math.min(220, Math.max(112, maxPreviewWidth / 2));
        if (!code && !cardNavigator.isEmpty()) heightDp = Math.min(300, maxPreviewWidth);
        dimensions.height = Math.round(heightDp * getResources().getDisplayMetrics().density);
        binding.mainImage.setLayoutParams(dimensions);

        binding.nestValueLabel.setVisibility(value ? View.VISIBLE : View.GONE);
        binding.nestValueLabel.setText(code && format != null && !nestShowingQr
                ? getString(valueLabel()) + " · " + format.prettyName() : getString(valueLabel()));
        binding.nestCopyCode.setVisibility(value ? View.VISIBLE : View.GONE);
        binding.nestBrightness.setVisibility(code ? View.VISIBLE : View.GONE);
        // Keep the entire value in the text view for copy/details, and visually wrap
        // longer machine-readable payloads rather than a single giant clipped line.
        String raw = code && barcodeIdString != null && !barcodeIdString.isEmpty()
                ? barcodeIdString : cardIdString;
        binding.mainImageDescription.setTextSize(raw != null && raw.length() <= 22 ? 21 : 16);
        boolean separateNumber = code && cardIdString != null && !cardIdString.isEmpty()
                && !cardIdString.equals(raw);
        binding.nestCardNumber.setVisibility(separateNumber ? View.VISIBLE : View.GONE);
        binding.nestCardNumber.setText(separateNumber ? getString(R.string.cardId) + ": " + cardIdString : "");
    }

    private void updateMainImageAccessibility() {
        // The same image view can represent barcode/front/back states, so accessibility actions must track that role.
        int accessibilityClickAction;
        LoyaltyCardImageType currentImageType = cardNavigator.getCurrent();
        if (currentImageType == LoyaltyCardImageType.IMAGE_FRONT) {
            accessibilityClickAction = R.string.zoomFrontImage;
        } else if (currentImageType == LoyaltyCardImageType.IMAGE_BACK) {
            accessibilityClickAction = R.string.zoomBackImage;
        } else {
            accessibilityClickAction = R.string.moveBarcodeToTopOfScreen;
        }

        ViewCompat.replaceAccessibilityAction(
                binding.mainImage,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                getString(accessibilityClickAction),
                null
        );

        int accessibilityLongPressAction;
        LoyaltyCardImageType nextImageType = cardNavigator.peekNext(true);
        if (nextImageType == LoyaltyCardImageType.IMAGE_FRONT) {
            accessibilityLongPressAction = R.string.switchToFrontImage;
        } else if (nextImageType == LoyaltyCardImageType.IMAGE_BACK) {
            accessibilityLongPressAction = R.string.switchToBackImage;
        } else {
            accessibilityLongPressAction = R.string.switchToBarcode;
        }

        ViewCompat.replaceAccessibilityAction(
                binding.mainImage,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                getString(accessibilityLongPressAction),
                null
        );
    }

    private void updateMainImagePreviousNextButtons() {
        if (cardNavigator.size() < 2) {
            binding.mainLeftButton.setVisibility(View.GONE);
            binding.mainRightButton.setVisibility(View.GONE);
            binding.mainLeftButton.setOnClickListener(null);
            binding.mainRightButton.setOnClickListener(null);
            return;
        }

        final ImageButton previousButton;
        final ImageButton nextButton;
        // In RTL, the visual left/right buttons map to opposite logical navigation directions.
        if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
            previousButton = binding.mainRightButton;
            nextButton = binding.mainLeftButton;
        } else {
            previousButton = binding.mainLeftButton;
            nextButton = binding.mainRightButton;
        }

        if (cardNavigator.canGoPrevious()) {
            previousButton.setVisibility(View.VISIBLE);
            previousButton.setOnClickListener(view -> setMainImage(false, false));
        } else {
            previousButton.setVisibility(View.INVISIBLE);
            previousButton.setOnClickListener(null);
        }

        if (cardNavigator.canGoNext()) {
            nextButton.setVisibility(View.VISIBLE);
            nextButton.setOnClickListener(view -> setMainImage(true, false));
        } else {
            nextButton.setVisibility(View.INVISIBLE);
            nextButton.setOnClickListener(null);
        }
    }

    /**
     * Fullscreen hides system chrome and moves the barcode higher on screen so scanners can read
     * it even when the whole device does not fit cleanly in front of the reader.
     */
    private void setFullscreen(boolean enabled) {
        isFullscreen = enabled;
        ActionBar actionBar = getSupportActionBar();

        if (enabled && !cardNavigator.isEmpty()) {
            barcodeRenderTarget = binding.fullscreenImage;
            binding.container.setVisibility(View.GONE);
            binding.fullscreenLayout.setVisibility(View.VISIBLE);
            // Square barcodes resize uniformly, and Data Matrix behaves similarly, so width-only scaling adds no value.
            binding.setWidthLayout.setVisibility(
                    format == null || format.isSquare() || format.format() == com.google.zxing.BarcodeFormat.DATA_MATRIX
                            ? View.GONE
                            : View.VISIBLE
            );
            renderCurrentMainImage(true);
            syncFullscreenScalers();

            if (actionBar != null) {
                actionBar.hide();
            }

            binding.bottomAppBar.setVisibility(View.GONE);
            binding.fabEdit.setVisibility(View.GONE);
            setFullscreenMode();
        } else {
            barcodeRenderTarget = binding.mainImage;
            binding.container.setVisibility(View.VISIBLE);
            binding.fullscreenLayout.setVisibility(View.GONE);
            renderCurrentMainImage(true);

            if (actionBar != null) {
                actionBar.show();
            }

            binding.bottomAppBar.setVisibility(View.VISIBLE);
            binding.fabEdit.setVisibility(
                    familyCards == null || (familySnapshot != null && familySnapshot.getEditable())
                            ? View.VISIBLE : View.GONE);
            unsetFullscreenMode();
        }
        Log.d("setFullScreen", "Is full screen enabled? " + enabled + " Zoom Level = " + binding.barcodeScaler.getProgress());
    }

    @SuppressWarnings("deprecation")
    private void setFullscreenMode() {
        Window window = getWindow();
        if (window == null) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController wic = window.getInsetsController();
            if (wic != null) {
                wic.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                wic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
            return;
        }

        window.getDecorView().setSystemUiVisibility(
                window.getDecorView().getSystemUiVisibility()
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    @SuppressWarnings("deprecation")
    private void unsetFullscreenMode() {
        Window window = getWindow();
        if (window == null) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(true);
            WindowInsetsController wic = window.getInsetsController();
            if (wic != null) {
                wic.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                wic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT);
            }
            return;
        }

        window.getDecorView().setSystemUiVisibility(
                window.getDecorView().getSystemUiVisibility()
                        & ~View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        & ~View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    private void copyCardIdToClipboard() {
        String value = binding.mainImageDescription.getText().toString();

        if (value == null || value.isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_copy, Toast.LENGTH_SHORT).show();
            return;
        }

        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(getString(valueLabel()), value);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        if (cm != null) cm.setPrimaryClip(clip);

        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
    }
}
