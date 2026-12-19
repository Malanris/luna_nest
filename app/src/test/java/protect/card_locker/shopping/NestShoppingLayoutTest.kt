package protect.card_locker.shopping

import org.junit.Assert.assertEquals
import org.junit.Test

class NestShoppingLayoutTest {
    @Test
    fun narrowWindowsUseTheSelectedPanelPosition() {
        assertEquals(ShoppingLayout.SLIDE_RIGHT, shoppingLayout(360f, BoughtPosition.RIGHT, false))
        assertEquals(ShoppingLayout.SLIDE_LEFT, shoppingLayout(420f, BoughtPosition.LEFT, false))
        assertEquals(ShoppingLayout.STACKED, shoppingLayout(390f, BoughtPosition.BOTTOM, true))
        assertEquals(BoughtPosition.RIGHT, BoughtPosition.read(null))
        assertEquals(BoughtPosition.RIGHT, BoughtPosition.read("unknown"))
        assertEquals(BoughtPosition.LEFT, BoughtPosition.read("left"))
    }

    @Test
    fun wideWindowsAlwaysShowBothColumnsAndCanSwap() {
        assertEquals(ShoppingLayout.SLIDE_LEFT, shoppingLayout(599f, BoughtPosition.LEFT, false))
        assertEquals(ShoppingLayout.BOUGHT_RIGHT, shoppingLayout(600f, BoughtPosition.LEFT, false))
        assertEquals(ShoppingLayout.BOUGHT_LEFT, shoppingLayout(720f, BoughtPosition.BOTTOM, true))
        assertEquals(ShoppingLayout.BOUGHT_RIGHT, shoppingLayout(532f, BoughtPosition.BOTTOM, false, true))
    }
}
