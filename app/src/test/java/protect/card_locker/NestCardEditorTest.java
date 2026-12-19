package protect.card_locker;

import android.view.View;
import android.widget.EditText;
import com.google.android.material.tabs.TabLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class NestCardEditorTest {
    @Test
    public void barcodeAndQrHaveIndependentTabsAndKeepDraft() {
        try (var controller = Robolectric.buildActivity(LoyaltyCardEditActivity.class).setup()) {
            var a = controller.get();
            TabLayout tabs = a.findViewById(R.id.tabs);
            assertEquals(5, tabs.getTabCount());
            View barcode = a.findViewById(R.id.nest_barcode_part);
            View qr = a.findViewById(R.id.nest_qr_part);
            EditText qrValue = a.findViewById(R.id.nest_qr_value);
            assertFalse(barcode.isShown());
            assertFalse(qr.isShown());
            tabs.selectTab(tabs.getTabAt(2));
            assertTrue(qr.isShown());
            assertFalse(barcode.isShown());
            qrValue.setText("Synthetic QR for testing");
            tabs.selectTab(tabs.getTabAt(1));
            assertTrue(barcode.isShown());
            assertFalse(qr.isShown());
            assertEquals(View.GONE, a.findViewById(R.id.nest_barcode_advanced).getVisibility());
            a.findViewById(R.id.nest_barcode_more).performClick();
            assertEquals(View.VISIBLE, a.findViewById(R.id.nest_barcode_advanced).getVisibility());
            tabs.selectTab(tabs.getTabAt(2));
            assertEquals("Synthetic QR for testing", qrValue.getText().toString());
            assertTrue(a.findViewById(R.id.fabSave).isShown());
        }
    }
}
