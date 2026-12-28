package protect.card_locker;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.pdf417.PDF417Reader;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import protect.card_locker.cardview.LoyaltyCardViewActivity;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "en")
public class NestCardViewerTest {
    @Test
    public void actualViewerKeepsExactCopyValuesAndBrightnessAcrossTabs() {
        Context context = ApplicationProvider.getApplicationContext();
        try (DBHelper helper = new DBHelper(context)) {
            SQLiteDatabase db = helper.getWritableDatabase();
            String number = "0000198765432";
            String barcode = "Synthetic PDF417 card";
            String qr = "Test QR с пробелами\n ";
            int id = (int) DBHelper.insertLoyaltyCard(db, context, "Test shop", "", null, null,
                    BigDecimal.ZERO, null, number, barcode, CatimaBarcode.fromBarcode(BarcodeFormat.PDF_417),
                    StandardCharsets.UTF_8, Color.BLUE, 0, null, 0);
            DBHelper.setNestCodes(db, id, qr, false);
            Intent intent = new Intent().putExtra(LoyaltyCardViewActivity.BUNDLE_ID, id);
            try (var controller = Robolectric.buildActivity(LoyaltyCardViewActivity.class, intent).setup()) {
                LoyaltyCardViewActivity activity = controller.get();
                TextView merchant = activity.findViewById(R.id.nest_card_merchant);
                TextView value = activity.findViewById(R.id.main_image_description);
                TextView brightness = activity.findViewById(R.id.nest_brightness);
                assertEquals("Test shop", merchant.getText().toString());
                assertEquals(barcode, value.getText().toString());
                TextView cardNumber = activity.findViewById(R.id.nest_card_number);
                assertEquals(View.VISIBLE, cardNumber.getVisibility());
                assertTrue(cardNumber.getText().toString().endsWith(number));
                assertEquals(View.VISIBLE, activity.findViewById(R.id.fabEdit).getVisibility());
                activity.findViewById(R.id.nest_copy_code).performClick();
                ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                assertEquals(barcode, clipboard.getPrimaryClip().getItemAt(0).getText().toString());

                MaterialButtonToggleGroup tabs = activity.findViewById(R.id.nest_code_toggle);
                assertEquals(View.VISIBLE, tabs.getVisibility());
                tabs.check(R.id.nest_show_qr);
                assertEquals(qr, value.getText().toString());
                assertEquals(View.VISIBLE, activity.findViewById(R.id.nest_copy_code).getVisibility());
                activity.findViewById(R.id.nest_copy_code).performClick();
                assertEquals(qr, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
                tabs.check(R.id.nest_show_barcode);
                assertEquals(barcode, value.getText().toString());

                float original = activity.getWindow().getAttributes().screenBrightness;
                brightness.performClick();
                assertEquals(original == 1F ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : 1F,
                        activity.getWindow().getAttributes().screenBrightness, 0F);
                brightness.performClick();
                assertEquals(original, activity.getWindow().getAttributes().screenBrightness, 0F);
            } finally {
                DBHelper.deleteLoyaltyCard(db, context, id);
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void pdf417ViewerUsesHorizontalBitmapAndDecodesOriginal() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ImageView image = new ImageView(context);
        image.layout(0, 0, 400, 780); // narrow tall phone viewport
        String payload = "Synthetic STORE 0000123456789";
        var writer = new BarcodeImageWriterTask(context, image, payload,
                CatimaBarcode.fromBarcode(BarcodeFormat.PDF_417), StandardCharsets.ISO_8859_1,
                null, false, null, true, false, true, () -> true);
        Bitmap bitmap = writer.call();
        assertNotNull(bitmap);
        assertTrue("PDF417 should be landscape, not a rotated strip", bitmap.getWidth() > bitmap.getHeight());
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        BinaryBitmap encoded = new BinaryBitmap(new HybridBinarizer(
                new RGBLuminanceSource(bitmap.getWidth(), bitmap.getHeight(), pixels)));
        assertEquals(payload, new PDF417Reader().decode(encoded).getText());
    }
}
