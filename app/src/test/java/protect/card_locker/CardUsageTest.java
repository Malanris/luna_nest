package protect.card_locker;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.google.zxing.BarcodeFormat;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import protect.card_locker.cardview.LoyaltyCardViewActivity;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static protect.card_locker.DBHelper.LoyaltyCardArchiveFilter.Unarchived;
import static protect.card_locker.DBHelper.LoyaltyCardOrder.Alpha;
import static protect.card_locker.DBHelper.LoyaltyCardOrder.LastUsed;
import static protect.card_locker.DBHelper.LoyaltyCardOrder.MostUsed;
import static protect.card_locker.DBHelper.LoyaltyCardOrderDirection.Ascending;
import static protect.card_locker.DBHelper.LoyaltyCardOrderDirection.Descending;

@RunWith(RobolectricTestRunner.class)
public class CardUsageTest {
    private Context context;
    private DBHelper helper;
    private SQLiteDatabase db;

    @Before public void init() {
        context = ApplicationProvider.getApplicationContext();
        helper = TestHelpers.getEmptyDb(context);
        db = helper.getWritableDatabase();
    }

    @After public void close() {
        helper.close();
    }

    private int card(String name, long legacy) {
        return (int) DBHelper.insertLoyaltyCard(db, context, name, "", null, null, BigDecimal.ZERO,
                null, "428311627547", null, CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128),
                StandardCharsets.UTF_8, null, 0, legacy, 0);
    }

    private List<String> names(DBHelper.LoyaltyCardOrder order, DBHelper.LoyaltyCardOrderDirection direction) {
        List<String> names = new ArrayList<>();
        try (Cursor cards = DBHelper.getLoyaltyCardCursor(db, "", null, order, direction, Unarchived)) {
            while (cards.moveToNext()) names.add(cards.getString(cards.getColumnIndexOrThrow(DBHelper.LoyaltyCardDbIds.STORE)));
        }
        return names;
    }

    @Test public void nameFrequencyAndRecencyUseDifferentOrdersAndIgnoreLegacyInsertionTimes() {
        int bravo = card("Bravo", 50);
        int charlie = card("Charlie", 10);
        card("Alpha", 999999);
        DBHelper.recordNestCardDisplay(db, charlie, 100);
        DBHelper.recordNestCardDisplay(db, charlie, 101);
        DBHelper.recordNestCardDisplay(db, bravo, 102);

        assertEquals(List.of("Alpha", "Bravo", "Charlie"), names(Alpha, Ascending));
        assertEquals(List.of("Charlie", "Bravo", "Alpha"), names(MostUsed, Ascending));
        assertEquals(List.of("Bravo", "Charlie", "Alpha"), names(LastUsed, Ascending));
        assertEquals(List.of("Bravo", "Charlie", "Alpha"), names(MostUsed, Descending));
        assertEquals(List.of("Charlie", "Bravo", "Alpha"), names(LastUsed, Descending));
    }

    @Test public void migratedCardsKeepCodesAndBeginWithoutUsage() {
        int card = card("A saved card", 123);
        DBHelper.setNestCodes(db, card, "STATIC-QR", true);
        // Current schema with only the two additive columns removed is equivalent to e7.
        db.execSQL("ALTER TABLE cards DROP COLUMN nest_use_count");
        db.execSQL("ALTER TABLE cards DROP COLUMN nest_last_display");
        db.setVersion(21);
        helper.close();
        helper = new DBHelper(context);
        db = helper.getWritableDatabase();
        LoyaltyCard saved = DBHelper.getLoyaltyCard(context, db, card);
        assertEquals("STATIC-QR", saved.qrValue());
        assertEquals("428311627547", saved.cardId);
        assertEquals(123, saved.lastUsed);
        try (Cursor c = db.rawQuery("SELECT nest_use_count,nest_last_display FROM cards WHERE _id=?", new String[]{""+card})) {
            c.moveToFirst();
            assertNull(c.getString(0));
            assertNull(c.getString(1));
        }
    }

    @Test public void viewerCountsSuccessfulCodeDisplayOncePerOpening() {
        int id = card("Viewer", 0);
        Intent open = new Intent(context, LoyaltyCardViewActivity.class)
                .putExtra(LoyaltyCardViewActivity.BUNDLE_ID, id);
        try (var controller = Robolectric.buildActivity(LoyaltyCardViewActivity.class, open).setup()) {
            controller.get().onBarcodeImageWriterResult(true);
            controller.get().onBarcodeImageWriterResult(true);
            controller.recreate().get().onBarcodeImageWriterResult(true);
            try (Cursor count = db.rawQuery("SELECT nest_use_count FROM cards WHERE _id=?", new String[]{""+id})) {
                count.moveToFirst();
                assertEquals(1, count.getInt(0));
            }
        }
        try (var controller = Robolectric.buildActivity(LoyaltyCardViewActivity.class, open).setup()) {
            controller.get().onBarcodeImageWriterResult(true);
            try (Cursor count = db.rawQuery("SELECT nest_use_count FROM cards WHERE _id=?", new String[]{""+id})) {
                count.moveToFirst();
                assertEquals(2, count.getInt(0));
            }
        }
    }
}
