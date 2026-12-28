package protect.card_locker

import android.app.SearchManager
import android.content.Intent
import android.database.CursorIndexOutOfBoundsException
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModelProvider
import protect.card_locker.plans.OPEN_PLAN_REMINDER
import protect.card_locker.plans.PLAN_DAY_EXTRA
import protect.card_locker.plans.PlanReminderScheduler
import protect.card_locker.plans.firstPlanDate
import protect.card_locker.plans.lastPlanDate
import protect.card_locker.plans.NestPlansModel
import protect.card_locker.plans.NestPlansScreen
import protect.card_locker.plans.rememberPlansNow
import protect.card_locker.shopping.NestShoppingModel
import protect.card_locker.shopping.NestShoppingScreen
import protect.card_locker.family.NestLocalProfileGuard
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.familyrecords.FamilyRecordsModel
import protect.card_locker.familyrecords.FamilyRecordsScreen
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.calendar.parseSharedEvent
import protect.card_locker.nearby.NearbyCard
import protect.card_locker.nearby.CardsNearbyState
import protect.card_locker.nearby.CardsNearbyControls
import protect.card_locker.nearby.rememberCardsNearby
import protect.card_locker.nearby.NearbyStatus
import protect.card_locker.nearby.nearbyQueryKey
import protect.card_locker.nearby.cardStoreDistanceLabel
import protect.card_locker.nearby.CardDistanceDisplay
import protect.card_locker.nearby.rememberShowCardDistance
import protect.card_locker.nearby.nearbySearchSettings
import protect.card_locker.nearby.hasNearbyPermission
import androidx.compose.runtime.LaunchedEffect
import protect.card_locker.familytasks.NestSharedTasksModel
import protect.card_locker.familytasks.SharedTaskScope
import protect.card_locker.familytasks.SharedTasksScreen
import protect.card_locker.familyrecords.SharedSection
import protect.card_locker.familytasks.NestSharedTasksActivity
import protect.card_locker.tasks.NestTasksModel
import protect.card_locker.tasks.NestTasksScreen
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.SearchView
import androidx.core.content.edit
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayout.OnTabSelectedListener
import protect.card_locker.DBHelper.LoyaltyCardOrder
import protect.card_locker.DBHelper.LoyaltyCardOrderDirection
import protect.card_locker.LoyaltyCardCursorAdapter.CardAdapterListener
import protect.card_locker.cardview.LoyaltyCardViewActivity
import protect.card_locker.databinding.ContentMainBinding
import protect.card_locker.databinding.MainActivityBinding
import protect.card_locker.preferences.Settings
import protect.card_locker.preferences.SettingsActivity
import protect.card_locker.wearos.WearSyncPermissionRequester
import java.io.UnsupportedEncodingException
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

open class MainActivity : CatimaAppCompatActivity(), CardAdapterListener {
    protected open val opensNestHome: Boolean get() = false
    private var nestSection by mutableStateOf(NestSection.CARDS)
    private var nestCardCount by mutableIntStateOf(-1)
    private var nearbyLocalCards by mutableStateOf<List<NearbyCard>>(emptyList())
    private var localNearbyState = CardsNearbyState()
    private var localShowDistance = true
    private var cardsWorkActive by mutableStateOf(false)
    private var localNearbyFilter by mutableStateOf(false)
    private var localDistanceOrder by mutableStateOf(false)
    private var localNearbyRefresh by mutableIntStateOf(0)

    private fun changeLocalNearbyFilter(value: Boolean) {
        localNearbyFilter = value
        updateLoyaltyCardList(false, false)
    }

    private fun setLocalDistanceSort(value: Boolean) {
        localDistanceOrder = value
        getSharedPreferences("nest_local_card_distance_sort", MODE_PRIVATE).edit { putBoolean("enabled", value) }
        updateLoyaltyCardList(false, false)
    }

    private var nestUsesFamilyRecords by mutableStateOf(false)
    private val nestShoppingModel by lazy { ViewModelProvider(this)[NestShoppingModel::class.java] }
    private val nestPlansModel by lazy { ViewModelProvider(this)[NestPlansModel::class.java] }
    private val nestTasksModel by lazy { ViewModelProvider(this)[NestTasksModel::class.java] }
    private var nestJumpToPlanDay by mutableStateOf<LocalDate?>(null)
    private lateinit var nestPageSwitcher: NestPageSwitcher
    private val nestPages = mutableMapOf<Pair<NestSection, Boolean>, View>()
    private val familyAccount by lazy { ViewModelProvider(this)[NestFamilyAccountModel::class.java] }
    private val familyRecords by lazy { ViewModelProvider(this)[FamilyRecordsModel::class.java] }
    private val familyTasks by lazy { ViewModelProvider(this)[NestSharedTasksModel::class.java] }
    private var openLocalPlanReminder by mutableStateOf(false)
    private lateinit var binding: MainActivityBinding
    private lateinit var contentMainBinding: ContentMainBinding
    private lateinit var mDatabase: SQLiteDatabase
    private lateinit var mAdapter: LoyaltyCardCursorAdapter
    private var mCurrentActionMode: ActionMode? = null
    private var mSearchView: SearchView? = null
    private var mLoyaltyCardCount = 0
    @JvmField
    var mFilter: String = ""
    private var currentQuery = ""
    private var finalQuery = ""
    private var mGroup: Any? = null
    private var mOrder: LoyaltyCardOrder = LoyaltyCardOrder.Alpha
    private var mOrderDirection: LoyaltyCardOrderDirection = LoyaltyCardOrderDirection.Ascending
    private var selectedTab: Int = 0
    private lateinit var groupsTabLayout: TabLayout
    private lateinit var mUpdateLoyaltyCardListRunnable: Runnable
    private lateinit var mBarcodeScannerLauncher: ActivityResultLauncher<Intent>
    private lateinit var mSettingsLauncher: ActivityResultLauncher<Intent>
    private lateinit var mWearSyncPermissionRequester: WearSyncPermissionRequester

    private val mCurrentActionModeCallback: ActionMode.Callback = object : ActionMode.Callback {
        override fun onCreateActionMode(inputMode: ActionMode, inputMenu: Menu?): Boolean {
            inputMode.menuInflater.inflate(R.menu.card_longclick_menu, inputMenu)
            return true
        }

        override fun onPrepareActionMode(inputMode: ActionMode?, inputMenu: Menu?): Boolean {
            return false
        }

        override fun onActionItemClicked(inputMode: ActionMode, inputItem: MenuItem): Boolean {
            when (inputItem.itemId) {
                R.id.action_share -> {
                    try {
                        ImportURIHelper(this@MainActivity).startShareIntent(mAdapter.getSelectedItems())
                    } catch (e: UnsupportedEncodingException) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.failedGeneratingShareURL,
                            Toast.LENGTH_LONG
                        ).show()
                        e.printStackTrace()
                    }
                    inputMode.finish()
                    return true
                }
                R.id.action_edit -> {
                    require(mAdapter.selectedItemCount == 1) { "Cannot edit more than 1 card at a time" }

                    startActivity(
                        Intent(applicationContext, LoyaltyCardEditActivity::class.java).apply {
                            putExtras(Bundle().apply {
                                putInt(
                                    LoyaltyCardEditActivity.BUNDLE_ID,
                                    mAdapter.getSelectedItems()[0].id
                                )
                                putBoolean(LoyaltyCardEditActivity.BUNDLE_UPDATE, true)
                            })
                        }
                    )

                    inputMode.finish()
                    return true
                }
                R.id.action_duplicate -> {
                    require(mAdapter.selectedItemCount == 1) { "Cannot duplicate more than 1 card at a time" }

                    startActivity(
                        Intent(applicationContext, LoyaltyCardEditActivity::class.java).apply {
                            putExtras(Bundle().apply {
                                putInt(
                                    LoyaltyCardEditActivity.BUNDLE_ID,
                                    mAdapter.getSelectedItems()[0].id
                                )
                                putBoolean(LoyaltyCardEditActivity.BUNDLE_DUPLICATE_ID, true)
                            })
                        }
                    )

                    inputMode.finish()
                    return true
                }
                R.id.action_delete -> {
                    MaterialAlertDialogBuilder(this@MainActivity).apply {
                        // The following may seem weird, but it is necessary to give translators enough flexibility.
                        // For example, in Russian, Android's plural quantity "one" actually refers to "any number ending on 1 but not ending in 11".
                        // So while in English the extra non-plural form seems unnecessary duplication, it is necessary to give translators enough flexibility.
                        // In here, we use the plain string when meaning exactly 1, and otherwise use the plural forms
                        if (mAdapter.selectedItemCount == 1) {
                            setTitle(R.string.deleteTitle)
                            setMessage(R.string.deleteConfirmation)
                        } else {
                            setTitle(
                                getResources().getQuantityString(
                                    R.plurals.deleteCardsTitle,
                                    mAdapter.selectedItemCount,
                                    mAdapter.selectedItemCount
                                )
                            )
                            setMessage(
                                getResources().getQuantityString(
                                    R.plurals.deleteCardsConfirmation,
                                    mAdapter.selectedItemCount,
                                    mAdapter.selectedItemCount
                                )
                            )
                        }

                        setPositiveButton(
                            R.string.confirm
                        ) { dialog, _ ->
                            for (loyaltyCard in mAdapter.getSelectedItems()) {
                                Log.d(TAG, "Deleting card: " + loyaltyCard.id)

                                DBHelper.deleteLoyaltyCard(mDatabase, this@MainActivity, loyaltyCard.id)
                            }
                            val tab = groupsTabLayout.getTabAt(selectedTab)
                            mGroup = tab?.tag

                            updateLoyaltyCardList(true)
                            dialog.dismiss()
                        }

                        setNegativeButton(R.string.cancel) { dialog, _ ->
                            dialog.dismiss()
                        }
                    }.create().show()

                    return true
                }
                R.id.action_archive -> {
                    for (loyaltyCard in mAdapter.getSelectedItems()) {
                        Log.d(TAG, "Archiving card: " + loyaltyCard.id)
                        DBHelper.updateLoyaltyCardArchiveStatus(mDatabase, this@MainActivity, loyaltyCard.id, 1)
                        updateLoyaltyCardList(false)
                        inputMode.finish()
                        invalidateOptionsMenu()
                    }
                    return true
                }
                R.id.action_unarchive -> {
                    for (loyaltyCard in mAdapter.getSelectedItems()) {
                        Log.d(TAG, "Unarchiving card: " + loyaltyCard.id)
                        DBHelper.updateLoyaltyCardArchiveStatus(mDatabase, this@MainActivity, loyaltyCard.id, 0)
                        updateLoyaltyCardList(false)
                        inputMode.finish()
                        invalidateOptionsMenu()
                    }
                    return true
                }
                R.id.action_star -> {
                    for (loyaltyCard in mAdapter.getSelectedItems()) {
                        Log.d(TAG, "Starring card: " + loyaltyCard.id)
                        DBHelper.updateLoyaltyCardStarStatus(mDatabase, this@MainActivity, loyaltyCard.id, 1)
                        updateLoyaltyCardList(false)
                        inputMode.finish()
                    }
                    return true
                }
                R.id.action_unstar -> {
                    for (loyaltyCard in mAdapter.getSelectedItems()) {
                        Log.d(TAG, "Unstarring card: " + loyaltyCard.id)
                        DBHelper.updateLoyaltyCardStarStatus(mDatabase, this@MainActivity, loyaltyCard.id, 0)
                        updateLoyaltyCardList(false)
                        inputMode.finish()
                    }
                    return true
                }
            }

            return false
        }

        override fun onDestroyActionMode(inputMode: ActionMode?) {
            mAdapter.clearSelections()
            mCurrentActionMode = null
        }
    }

    override fun onCreate(inputSavedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(inputSavedInstanceState)

        // Delete old cache files
        // These could be temporary images for the cropper, temporary images in LoyaltyCard toBundle/writeParcel/ etc.
        Thread {
            val twentyFourHoursAgo = System.currentTimeMillis() - (1000 * 60 * 60 * 24)
            val tempFiles = cacheDir.listFiles()

            if (tempFiles == null) {
                Log.e(
                    TAG,
                    "getCacheDir().listFiles() somehow returned null, this should never happen... Skipping cache cleanup..."
                )
                return@Thread
            }
            for (file in tempFiles) {
                if (file.lastModified() < twentyFourHoursAgo) {
                    if (!file.delete()) {
                        Log.w(TAG, "Failed to delete cache file " + file.path)
                    }
                }
            }
        }.start()

        // We should extract the share intent after we called the super.onCreate as it may need to spawn a dialog window and the app needs to be initialized to not crash
        extractIntentFields(intent)

        binding = MainActivityBinding.inflate(layoutInflater)
        setContentView(binding.getRoot())
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val bars = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val insets = windowInsets.getInsets(
                if (usesNestKeyboard(nestSection)) bars or WindowInsetsCompat.Type.ime() else bars
            )
            val margins = view.layoutParams as ViewGroup.MarginLayoutParams
            if (margins.leftMargin != insets.left || margins.topMargin != insets.top ||
                margins.rightMargin != insets.right || margins.bottomMargin != insets.bottom
            ) {
                margins.setMargins(insets.left, insets.top, insets.right, insets.bottom)
                view.layoutParams = margins
            }
            WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(binding.toolbar)
        setupNestPages(inputSavedInstanceState)
        handlePlanReminder(intent)
        groupsTabLayout = binding.groups
        contentMainBinding = ContentMainBinding.bind(binding.include.getRoot())

        mDatabase = DBHelper(this).writableDatabase

        mUpdateLoyaltyCardListRunnable = Runnable {
            updateLoyaltyCardList(false)
        }

        groupsTabLayout.addOnTabSelectedListener(object : OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTab = tab.position
                Log.d("onTabSelected", "Tab Position " + tab.position)
                mGroup = tab.tag
                updateLoyaltyCardList(false)
                // Store active tab in Shared Preference to restore next app launch
                applicationContext.getSharedPreferences(
                    getString(R.string.sharedpreference_active_tab),
                    MODE_PRIVATE
                ).edit {
                    putInt(
                        getString(R.string.sharedpreference_active_tab),
                        tab.position
                    )
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {
            }

            override fun onTabReselected(tab: TabLayout.Tab?) {
            }
        })

        mAdapter = LoyaltyCardCursorAdapter(this, null, this, mUpdateLoyaltyCardListRunnable)
        contentMainBinding.list.setAdapter(mAdapter)
        registerForContextMenu(contentMainBinding.list)

        mBarcodeScannerLauncher = registerForActivityResult(
            StartActivityForResult(),
            ActivityResultCallback registerForActivityResult@{ result: ActivityResult? ->
                // Exit early if the user cancelled the scan (pressed back/home)
                if (result == null || result.resultCode != RESULT_OK) {
                    return@registerForActivityResult
                }

                startActivity(
                    Intent(applicationContext, LoyaltyCardEditActivity::class.java).apply {
                        putExtras(result.data!!.extras!!)
                    }
                )
            })

        mSettingsLauncher = registerForActivityResult(
            StartActivityForResult()
        ) { result: ActivityResult? ->
            if (result?.resultCode == RESULT_OK) {
                val intent = result.data
                if (intent != null && intent.getBooleanExtra(RESTART_ACTIVITY_INTENT, false)) {
                    recreate()
                }
            }
        }

        mWearSyncPermissionRequester = WearSyncPermissionRequester(this, this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (nestSection == NestSection.CARDS && !nestUsesFamilyRecords && mSearchView?.isIconified == false) {
                    mSearchView?.isIconified = true
                } else if (opensNestHome && nestSection != NestSection.HOME) {
                    selectNestSection(NestSection.HOME)
                } else {
                    finish()
                }
            }
        })
    }

    private fun setupNestPages(savedState: Bundle?) {
        val restored = savedState?.getString("nest_section")
        nestSection = NestSection.entries.firstOrNull { it.name == restored }
            ?: if (opensNestHome) NestSection.HOME else NestSection.CARDS

        binding.nestCardsPage.setBackgroundColor(Utils.resolveBackgroundColor(this))
        val toolbarColor = if (Utils.isDarkModeEnabled(this)) R.color.md_theme_dark_primary
            else R.color.md_theme_light_primary
        binding.toolbar.setTitleTextColor(ContextCompat.getColor(this, toolbarColor))
        binding.toolbar.setBackgroundColor(Utils.resolveBackgroundColor(this))
        supportActionBar?.setDisplayShowTitleEnabled(false)

        nestUsesFamilyRecords = NestLocalProfileGuard(applicationContext).restrictToPrimary()
        localShowDistance = CardDistanceDisplay.isShown(this)
        localNearbyState = CardsNearbyState(nearbySearchSettings(this).enabled, hasNearbyPermission(this))
        localNearbyFilter = savedState?.getBoolean("nearby_cards_filter", false) ?: false
        localDistanceOrder = getSharedPreferences("nest_local_card_distance_sort", MODE_PRIVATE).getBoolean("enabled", false)
        binding.nearbyControls.setContent {
            NestTheme(this@MainActivity) {
                val visible = cardsWorkActive && !nestUsesFamilyRecords
                val state = rememberCardsNearby(nearbyLocalCards, "local", visible, localNearbyRefresh)
                val showDistance = rememberShowCardDistance()
                LaunchedEffect(state, cardsWorkActive, showDistance) {
                    if (cardsWorkActive && !nestUsesFamilyRecords) applyNearbyPresentation(state, showDistance)
                }
                if (nestCardCount > 0) {
                    CardsNearbyControls(state, localNearbyFilter, localDistanceOrder,
                        ::changeLocalNearbyFilter, { localNearbyRefresh++ }, showDistance,
                        { CardDistanceDisplay.setShown(this@MainActivity, it) })
                }
            }
        }
        nestPages[NestSection.CARDS to false] = binding.nestCardsPage
        nestPageSwitcher = NestPageSwitcher(binding.nestPageFrame)
        nestPageSwitcher.show(nestPage(nestSection), 0) { cardsWorkActive = nestSection == NestSection.CARDS }
        binding.nestNavigation.setContent {
            NestTheme(this) { NestNavigation(nestSection, ::selectNestSection) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!nestUsesFamilyRecords) return@repeatOnLifecycle
                familyAccount.restoreStoredSession()
                combine(snapshotFlow { if (openLocalPlanReminder || (nestSection == NestSection.CARDS && !cardsWorkActive)) 0 else familySyncGroup(nestSection) },
                    familyAccount.state) { group, state ->
                    group to state.activeFamily?.id?.takeIf { state.hasFamilyKey }?.let { familyId ->
                        state.account?.id?.let { actor -> SharedTaskScope(state.serverUrl.orEmpty(), actor, familyId) }
                    }
                }.distinctUntilChanged().collectLatest { (group, scope) ->
                    if (group == 0 || scope == null) return@collectLatest
                    while (true) {
                        if (group != 1) familyRecords.refresh(familyAccount)
                        if (group != 2) familyTasks.refresh(familyAccount)
                        delay(if (group == 2) 4_000L else 8_000L)
                    }
                }
            }
        }
    }

    private fun openFamilyAccount() = startActivity(NestSharedTasksActivity.intent(this))

    private fun nestPage(section: NestSection): View =
        nestPages.getOrPut(section to (section == NestSection.CARDS && nestUsesFamilyRecords)) {
        ComposeView(this).apply {
            when (section) {
                NestSection.SHOPPING -> id = R.id.nest_shopping_compose_page
                NestSection.PLANS -> id = R.id.nest_plans_compose_page
                NestSection.TASKS -> id = R.id.nest_tasks_compose_page
                else -> Unit
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            setContent {
                NestTheme(this@MainActivity) {
                    val shopping by nestShoppingModel.state.collectAsState()
                    val plans by nestPlansModel.state.collectAsState()
                    val tasks by nestTasksModel.state.collectAsState()
                    val now = if (section == NestSection.HOME || section == NestSection.PLANS || section == NestSection.TASKS) {
                        rememberPlansNow()
                    } else LocalDateTime.now()
                    val today = now.toLocalDate()
                    val nextPlan = remember(plans.events, now) { plans.events.firstOrNull { it.details.isUpcoming(now) } }
                    val accountState = if (nestUsesFamilyRecords) familyAccount.state.collectAsState().value else null
                    val remoteScope = accountState?.let { state ->
                        state.activeFamily?.let { family ->
                            state.account?.id?.let { actor -> SharedTaskScope(state.serverUrl.orEmpty(), actor, family.id) }
                        }
                    }
                    val remoteRecords = if (nestUsesFamilyRecords) {
                        familyRecords.state.collectAsState().value.takeIf {
                            remoteScope != null && accountState?.hasFamilyKey == true && it.scope == remoteScope
                        }?.records
                    } else null
                    val remoteTasks = if (nestUsesFamilyRecords) {
                        familyTasks.state.collectAsState().value.takeIf {
                            remoteScope != null && accountState?.hasFamilyKey == true && it.scope == remoteScope
                        }
                    } else null
                    val remoteEvents = remember(remoteRecords) { remoteRecords?.filter { it.kind == FamilyRecordKind.EVENT }
                        ?.mapNotNull { parseSharedEvent(it.payload) } }
                    NestDashboard(
                        section,
                        if (nestUsesFamilyRecords) remoteRecords?.count { it.kind == FamilyRecordKind.CARD } ?: -1 else nestCardCount,
                        shoppingCount = if (nestUsesFamilyRecords) remoteRecords?.count {
                            it.kind == FamilyRecordKind.SHOPPING_ITEM && !it.payload.optBoolean("bought")
                        } else shopping.pendingCount.takeUnless { shopping.loading || shopping.error },
                        planCount = if (nestUsesFamilyRecords) remoteEvents?.count { it.day == today } else
                            plans.events.count { it.details.day == today }.takeUnless { plans.loading || plans.error },
                        taskCount = if (nestUsesFamilyRecords) remoteTasks?.rows?.count { it.envelope.status != "done" } else
                            tasks.activeCount.takeUnless { tasks.loading || tasks.error },
                        nextPlan = nextPlan.takeUnless { nestUsesFamilyRecords },
                        onUpcomingClick = {
                            nestJumpToPlanDay = nextPlan?.details?.day
                            selectNestSection(NestSection.PLANS)
                        },
                        onSelect = ::selectNestSection,
                        plansContent = { modifier ->
                            if (nestUsesFamilyRecords && !openLocalPlanReminder)
                                FamilyRecordsScreen(SharedSection.EVENTS, familyAccount, familyRecords, ::openFamilyAccount, modifier)
                            else NestPlansScreen(plans, nestPlansModel, today, nestJumpToPlanDay,
                                { nestJumpToPlanDay = null }, modifier)
                        },
                        tasksContent = { modifier ->
                            if (nestUsesFamilyRecords) SharedTasksScreen(familyAccount, familyTasks,
                                accountState?.hasFamilyKey == true && remoteScope != null, ::openFamilyAccount, modifier)
                            else NestTasksScreen(tasks, nestTasksModel, today, nestSection == NestSection.TASKS,
                                rememberNestVerticalHinge(), modifier)
                        },
                        shoppingContent = { modifier ->
                            if (nestUsesFamilyRecords)
                                FamilyRecordsScreen(SharedSection.SHOPPING, familyAccount, familyRecords, ::openFamilyAccount, modifier,
                                    nestSection == NestSection.SHOPPING, rememberNestVerticalHinge())
                            else NestShoppingScreen(shopping, nestShoppingModel, nestSection == NestSection.SHOPPING,
                                rememberNestVerticalHinge(), modifier)
                        },
                        cardsContent = if (section == NestSection.CARDS && nestUsesFamilyRecords) {
                            { modifier: androidx.compose.ui.Modifier ->
                                FamilyRecordsScreen(SharedSection.CARDS, familyAccount, familyRecords, ::openFamilyAccount, modifier,
                                    active = cardsWorkActive)
                            }
                        } else null,
                        familyConnected = nestUsesFamilyRecords
                    ) {
                        mSettingsLauncher.launch(Intent(this@MainActivity, SettingsActivity::class.java))
                    }
                }
            }
            binding.nestPageFrame.addView(this)
        }
    }

    @androidx.compose.runtime.Composable
    private fun rememberNestVerticalHinge(): android.graphics.Rect? {
        val windowInfo = remember { WindowInfoTracker.getOrCreate(this).windowLayoutInfo(this) }
        val info by windowInfo.collectAsState(initial = null)
        return info?.displayFeatures?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }?.bounds
    }

    private fun usesNestInlineEditor(section: NestSection): Boolean =
        section == NestSection.SHOPPING || section == NestSection.TASKS

    private fun usesNestKeyboard(section: NestSection): Boolean =
        section == NestSection.CARDS || usesNestInlineEditor(section)

    private fun selectNestSection(target: NestSection) {
        openLocalPlanReminder = false
        selectNestLocalSection(target)
    }

    private fun selectNestLocalSection(target: NestSection) {
        val previous = nestSection
        if (previous == target) return
        if (usesNestKeyboard(previous)) {
            currentFocus?.clearFocus()
            ViewCompat.getWindowInsetsController(binding.root)?.hide(WindowInsetsCompat.Type.ime())
        }
        if (previous == NestSection.CARDS) mCurrentActionMode?.finish()
        val direction = nestSlideDirection(
            previous.ordinal, target.ordinal,
            binding.nestPageFrame.layoutDirection == View.LAYOUT_DIRECTION_RTL,
            Settings(this).getNestDisableTabAnimation()
        )
        cardsWorkActive = false
        nestSection = target
        if (usesNestKeyboard(previous) || usesNestKeyboard(target)) {
            ViewCompat.requestApplyInsets(binding.root)
        }
        nestPageSwitcher.show(nestPage(target), direction) {
            if (nestSection != target) return@show
            if (target != NestSection.CARDS) {
                // Discard the old page's metrics only after it has left the screen.
                applyNearbyPresentation(CardsNearbyState(nearbySearchSettings(this).enabled, hasNearbyPermission(this)),
                    CardDistanceDisplay.isShown(this))
            } else {
                cardsWorkActive = true
                // Optional services must not compete with the incoming page's first layout or slide.
                binding.nestPageFrame.post {
                    if (cardsWorkActive && nestSection == target && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        protect.card_locker.cardlogo.BrandLogos.refreshCatalog(this)
                        if (!nestUsesFamilyRecords) mWearSyncPermissionRequester.synchronize()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePlanReminder(intent)
    }

    private fun handlePlanReminder(intent: Intent) {
        if (intent.action != OPEN_PLAN_REMINDER) return
        val epoch = runCatching { intent.getLongExtra(PLAN_DAY_EXTRA, Long.MIN_VALUE) }.getOrNull() ?: return
        if (epoch !in firstPlanDate.toEpochDay()..lastPlanDate.toEpochDay()) return
        intent.removeExtra(PLAN_DAY_EXTRA)
        intent.action = null
        nestJumpToPlanDay = LocalDate.ofEpochDay(epoch)
        openLocalPlanReminder = true
        selectNestLocalSection(NestSection.PLANS)
    }

    override fun onResume() {
        super.onResume()
        if (nestSection == NestSection.CARDS) protect.card_locker.cardlogo.BrandLogos.refreshCatalog(this)
        PlanReminderScheduler.refresh(this)
        nestTasksModel.refresh()
        val familyMode = NestLocalProfileGuard(applicationContext).restrictToPrimary()
        if (nestUsesFamilyRecords != familyMode) {
            nestUsesFamilyRecords = familyMode
            cardsWorkActive = false
            nestPageSwitcher.show(nestPage(nestSection), 0) { cardsWorkActive = nestSection == NestSection.CARDS }
            invalidateOptionsMenu()
        }

        if (mCurrentActionMode != null) {
            mAdapter.clearSelections()
            mCurrentActionMode!!.finish()
        }

        if (mSearchView != null && !mSearchView!!.isIconified) {
            mFilter = mSearchView!!.query.toString()
        }
        // Start of active tab logic
        updateTabGroups(groupsTabLayout)

        // Restore selected tab from Shared Preference
        selectedTab = applicationContext.getSharedPreferences(
            getString(R.string.sharedpreference_active_tab),
            MODE_PRIVATE
        ).getInt(getString(R.string.sharedpreference_active_tab), 0)

        // Restore sort preferences from Shared Preferences
        mOrder = Utils.getLoyaltyCardOrder(this)
        mOrderDirection = Utils.getLoyaltyCardOrderDirection(this)

        mGroup = null

        if (groupsTabLayout.tabCount != 0) {
            var tab = groupsTabLayout.getTabAt(selectedTab)
            if (tab == null) {
                tab = groupsTabLayout.getTabAt(0)
            }

            groupsTabLayout.selectTab(tab)
            checkNotNull(tab)
            mGroup = tab.tag
        } else {
            scaleScreen()
        }

        updateLoyaltyCardList(true)

        // End of active tab logic

        binding.fabAdd.setOnClickListener {
            mBarcodeScannerLauncher.launch(
                Intent(applicationContext, ScanActivity::class.java).apply {
                    putExtras(Bundle().apply {
                        if (selectedTab != 0) {
                            putString(
                                LoyaltyCardEditActivity.BUNDLE_ADDGROUP,
                                groupsTabLayout.getTabAt(selectedTab)!!.text.toString()
                            )
                        }
                    })
                }
            )
        }
        binding.fabAdd.bringToFront()

        // Apply column count setting to card list
        val layoutManager = contentMainBinding.list.layoutManager as GridLayoutManager?
        if (layoutManager != null) {
            val settings = Settings(this)
            layoutManager.setSpanCount(settings.getPreferredColumnCount())
        }

        if (nestSection == NestSection.CARDS && !nestUsesFamilyRecords) mWearSyncPermissionRequester.synchronize()
    }

    private fun displayCardSetupOptions(menu: Menu, shouldShow: Boolean) {
        for (id in intArrayOf(R.id.action_search, R.id.action_display_options, R.id.action_sort)) {
            menu.findItem(id).isVisible = shouldShow
        }
    }

    private fun updateLoyaltyCardCount() {
        mLoyaltyCardCount = DBHelper.getLoyaltyCardCount(mDatabase)
        nestCardCount = mLoyaltyCardCount
        // Nearby feature reads only card row IDs and store titles, never codes or photos.
        nearbyLocalCards = mDatabase.query(DBHelper.LoyaltyCardDbIds.TABLE,
            arrayOf(DBHelper.LoyaltyCardDbIds.ID, DBHelper.LoyaltyCardDbIds.STORE),
            "${DBHelper.LoyaltyCardDbIds.ARCHIVE_STATUS}=0", null, null, null, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val title = cursor.getString(1).orEmpty()
                    if (title.isNotBlank()) add(NearbyCard(cursor.getInt(0).toString(), title))
                }
            }
        }
    }

    private fun applyNearbyPresentation(state: CardsNearbyState, showDistance: Boolean = localShowDistance) {
        if (localNearbyState == state && localShowDistance == showDistance) return
        val queryChanged = nearbyQueryKey(localNearbyState, localNearbyFilter, localDistanceOrder) !=
            nearbyQueryKey(state, localNearbyFilter, localDistanceOrder)
        val statusChanged = localNearbyState.status != state.status
        localNearbyState = state
        localShowDistance = showDistance
        if (!::mAdapter.isInitialized) return
        // Metric-only updates must not replace the cursor, close action mode or decode thumbnails again.
        if (queryChanged) {
            val layout = contentMainBinding.list.layoutManager as? GridLayoutManager
            val wasAtStart = layout?.findFirstVisibleItemPosition() == 0 &&
                !contentMainBinding.list.canScrollVertically(-1)
            updateLoyaltyCardList(false, false)
            // Stable IDs otherwise anchor the previously first store after the new distance sort.
            if (wasAtStart) layout?.scrollToPositionWithOffset(0, 0)
        } else {
            mAdapter.updateNearbyDistanceLabels(localDistanceLabels(state),
                CardDistanceDisplay.reserveLine(state, localShowDistance))
            if (statusChanged && localNearbyFilter) updateNearbyEmptyMessage()
        }
    }

    private fun localDistanceLabels(state: CardsNearbyState = localNearbyState): Map<Int, String> =
        if (!CardDistanceDisplay.reserveLine(state, localShowDistance)) emptyMap() else
        (state.searchedIds + state.distances.keys).mapNotNull { id ->
            val cardId = id.toIntOrNull() ?: return@mapNotNull null
            cardStoreDistanceLabel(this, state, id)?.let { cardId to it }
        }.toMap()

    private fun updateNearbyEmptyMessage() {
        if (localNearbyFilter && mAdapter.itemCount == 0 && mLoyaltyCardCount > 0) {
            contentMainBinding.noGroupCardsText.setText(if (localNearbyState.status == NearbyStatus.READY)
                R.string.nearby_cards_empty_filter else R.string.nearby_cards_wait_filter)
        }
    }

    private fun updateLoyaltyCardList(updateCount: Boolean, updateExternalDisplays: Boolean = true) {
        var group: Group? = null
        if (mGroup != null) {
            group = mGroup as Group
        }

        val archive = if (mAdapter.showingArchivedCards()) DBHelper.LoyaltyCardArchiveFilter.All
            else DBHelper.LoyaltyCardArchiveFilter.Unarchived
        val query = nearbyQueryKey(localNearbyState, localNearbyFilter, localDistanceOrder)
        mAdapter.setNearbyDistanceLabels(localDistanceLabels(),
            CardDistanceDisplay.reserveLine(localNearbyState, localShowDistance))
        if (updateCount) mAdapter.invalidateThumbnails()
        val previousCursor = mAdapter.mCursor
        mAdapter.swapCursor(DBHelper.getNearbyLoyaltyCardCursor(
            mDatabase, mFilter, group, mOrder, mOrderDirection, archive, query.filteredIds?.toList(), query.rankedIds
        ))
        if (previousCursor !== mAdapter.mCursor) previousCursor?.close()

        if (updateCount) {
            updateLoyaltyCardCount()
            // Update menu icons if necessary
            invalidateOptionsMenu()
        }

        if (mLoyaltyCardCount > 0) {
            // We want the cardList to be visible regardless of the filtered match count
            // to ensure that the noMatchingCardsText doesn't end up being shown below
            // the keyboard
            contentMainBinding.helpSection.visibility = View.GONE
            contentMainBinding.noGroupCardsText.visibility = View.GONE
            contentMainBinding.noGroupCardsText.setText(R.string.noGroupCards)

            if (mAdapter.itemCount > 0) {
                contentMainBinding.list.visibility = View.VISIBLE
                contentMainBinding.noMatchingCardsText.visibility = View.GONE
            } else {
                contentMainBinding.list.visibility = View.GONE
                if (localNearbyFilter) {
                    contentMainBinding.noMatchingCardsText.visibility = View.GONE
                    contentMainBinding.noGroupCardsText.setText(if (localNearbyState.status == NearbyStatus.READY)
                        R.string.nearby_cards_empty_filter else R.string.nearby_cards_wait_filter)
                    contentMainBinding.noGroupCardsText.visibility = View.VISIBLE
                } else if (!mFilter.isEmpty()) {
                    // Actual Empty Search Result
                    contentMainBinding.noMatchingCardsText.visibility = View.VISIBLE
                    contentMainBinding.noGroupCardsText.visibility = View.GONE
                } else {
                    // Group Tab with no Group Cards
                    contentMainBinding.noMatchingCardsText.visibility = View.GONE
                    contentMainBinding.noGroupCardsText.visibility = View.VISIBLE
                }
            }
        } else {
            contentMainBinding.list.visibility = View.GONE
            contentMainBinding.helpSection.visibility = View.VISIBLE

            contentMainBinding.noMatchingCardsText.visibility = View.GONE
            contentMainBinding.noGroupCardsText.visibility = View.GONE
        }

        if (mCurrentActionMode != null) {
            mCurrentActionMode!!.finish()
        }

        if (updateExternalDisplays) {
            ListWidget().updateAll(mAdapter.mContext)
            ShortcutHelper.updateShortcuts(mAdapter.mContext)
        }
    }

    private fun processParseResultList(parseResultList: MutableList<ParseResult?>) {
        require(!parseResultList.isEmpty()) { "parseResultList may not be empty" }

        Utils.makeUserChooseParseResultFromList(
            this@MainActivity,
            parseResultList,
            object : ParseResultListDisambiguatorCallback {
                override fun onUserChoseParseResult(parseResult: ParseResult) {
                    val intent =
                        Intent(applicationContext, LoyaltyCardEditActivity::class.java)
                    val bundle = parseResult.toLoyaltyCardBundle(this@MainActivity)
                    intent.putExtras(bundle)
                    startActivity(intent)
                }

                override fun onUserDismissedSelector() {
                    finish()
                }
            })
    }

    private fun onSharedIntent(intent: Intent) {
        val receivedAction = intent.action
        val receivedType = intent.type

        if (receivedAction == null || receivedType == null) {
            return
        }

        // Check for shared text
        if (receivedAction == Intent.ACTION_SEND && receivedType == "text/plain") {
            val loyaltyCard = LoyaltyCard()
            loyaltyCard.setCardId(intent.getStringExtra(Intent.EXTRA_TEXT)!!)
            processParseResultList(mutableListOf(ParseResult(ParseResultType.BARCODE_ONLY, loyaltyCard)))
        } else {
            // Parse whatever file was sent, regardless of opening or sharing
            val data: Uri? = when (receivedAction) {
                Intent.ACTION_VIEW -> {
                    intent.data
                }
                Intent.ACTION_SEND -> {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                else -> {
                    Log.e(TAG, "Wrong action type to parse intent")
                    return
                }
            }

            importFile(data, receivedType)
        }
    }

    private fun importFile(data: Uri?, receivedType: String) {
        lifecycleScope.launch {
            val parseResultList: MutableList<ParseResult?> = withContext(Dispatchers.IO) {
                try {
                    when {
                        receivedType.startsWith("image/") ->
                            Utils.retrieveBarcodesFromImage(this@MainActivity, data)

                        receivedType == "application/pdf" ->
                            Utils.retrieveBarcodesFromPdf(this@MainActivity, data)

                        receivedType == "application/vnd.apple.pkpass" ||
                                receivedType == "application/vnd-com.apple.pkpass" ->
                            Utils.retrieveBarcodesFromPkPass(this@MainActivity, data)
                        // FIXME: espass is not pkpass
                        // However, several users stated in https://github.com/CatimaLoyalty/Android/issues/2197 that the formats are extremely similar to the point they could rename an .espass file to .pkpass and have it imported
                        // So it makes sense to "unofficially" treat it as a PKPASS for now, even though not completely correct
                        receivedType == "application/vnd.espass-espass" ->
                            Utils.retrieveBarcodesFromPkPass(this@MainActivity, data)

                        receivedType == "application/vnd.apple.pkpasses" ->
                            Utils.retrieveBarcodesFromPkPasses(this@MainActivity, data)

                        else -> {
                            Log.e(TAG, "Wrong mime-type")
                            return@withContext null
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Parsing failed: $e");
                    e.printStackTrace();
                    Utils.showToast(this@MainActivity, R.string.errorReadingFile, Toast.LENGTH_LONG);
                    return@withContext null;
                }
            } ?: return@launch

            if (parseResultList.isEmpty()) {
                Utils.showToast(this@MainActivity, R.string.noBarcodeFound, Toast.LENGTH_LONG);
                finish()
                return@launch
            }

            processParseResultList(parseResultList)
        }
    }

    private fun extractIntentFields(intent: Intent) {
        onSharedIntent(intent)
    }

    fun updateTabGroups(groupsTabLayout: TabLayout) {
        val newGroups = DBHelper.getGroups(mDatabase)

        if (newGroups.isEmpty()) {
            groupsTabLayout.removeAllTabs()
            groupsTabLayout.visibility = View.GONE
            return
        }

        groupsTabLayout.removeAllTabs()
        groupsTabLayout.addTab(
            groupsTabLayout.newTab().apply {
                setText(R.string.all)
                tag = null
            },
            false
        )

        for (group in newGroups) {
            groupsTabLayout.addTab(
                groupsTabLayout.newTab().apply {
                    text = group._id
                    tag = group
                },
                false
            )
        }

        groupsTabLayout.visibility = View.VISIBLE
    }

    // Saving currentQuery to finalQuery for user, this will be used to restore search history, happens when user clicks a card from list
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("nest_section", nestSection.name)
        outState.putBoolean("nearby_cards_filter", localNearbyFilter)
        finalQuery = currentQuery
        // Putting the query also into outState for later use in onRestoreInstanceState when rotating screen
        if (mSearchView != null) {
            outState.putString(STATE_SEARCH_QUERY, finalQuery)
        }
    }

    // Restoring instance state when rotation of screen happens with the goal to restore search query for user
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        finalQuery = savedInstanceState.getString(STATE_SEARCH_QUERY, "")
    }

    override fun onCreateOptionsMenu(inputMenu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, inputMenu)

        displayCardSetupOptions(inputMenu, mLoyaltyCardCount > 0)

        val searchManager = getSystemService(SEARCH_SERVICE) as SearchManager?
        if (searchManager != null) {
            val searchMenuItem = inputMenu.findItem(R.id.action_search)
            mSearchView = searchMenuItem.actionView as SearchView?
            mSearchView!!.setSearchableInfo(searchManager.getSearchableInfo(componentName))
            mSearchView!!.setSubmitButtonEnabled(false)
            mSearchView!!.setOnCloseListener {
                invalidateOptionsMenu()
                false
            }

            /*
             * On Android 13 and later, pressing Back while the search view is open hides the keyboard
             * and collapses the search view at the same time.
             * This brings back the old behavior on Android 12 and lower: pressing Back once
             * hides the keyboard, press again while keyboard is hidden to collapse the search view.
             */
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                searchMenuItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
                    override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                        return true
                    }

                    override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                        if (mSearchView!!.hasFocus()) {
                            mSearchView!!.clearFocus()
                            return false
                        }
                        currentQuery = ""
                        mFilter = ""
                        updateLoyaltyCardList(false)
                        return true
                    }
                })
            }

            mSearchView!!.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean {
                    return false
                }

                override fun onQueryTextChange(newText: String): Boolean {
                    mFilter = newText
                    // New logic to ensure search history after coming back from picked card - user will see the last search query
                    if (newText.isEmpty()) {
                        if (!finalQuery.isEmpty()) {
                            // Setting the query text for user after coming back from picked card from finalQuery
                            mSearchView!!.setQuery(finalQuery, false)
                        } else if (!currentQuery.isEmpty()) {
                            // Else if is needed in case user deletes search - expected behaviour is to show all cards
                            currentQuery = ""
                            mSearchView!!.setQuery(currentQuery, false)
                        }
                    } else {
                        // Setting search query each time user changes the text in search to temporary variable to be used later in finalQuery String which will be used to restore search history
                        currentQuery = newText
                    }
                    val currentTab =
                        groupsTabLayout.getTabAt(groupsTabLayout.selectedTabPosition)
                    mGroup = currentTab?.tag

                    updateLoyaltyCardList(false)

                    return true
                }
            })
            // Check if we came from a picked card back to search, in that case we want to show the search view with previous search query
            if (!finalQuery.isEmpty()) {
                // Expand the search view to show the query
                searchMenuItem.expandActionView()
                // Setting the query text to empty String due to behaviour of onQueryTextChange after coming back from picked card - onQueryTextChange is called automatically without users interaction
                finalQuery = ""
                mSearchView!!.setQuery(currentQuery, false)
            }
        }

        return super.onCreateOptionsMenu(inputMenu)
    }

    override fun onOptionsItemSelected(inputItem: MenuItem): Boolean {
        when (inputItem.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
            }
            R.id.action_display_options -> {
                mAdapter.showDisplayOptionsDialog()
                invalidateOptionsMenu()
                return true
            }
            R.id.action_sort -> {
                showCardSortDialog(this, LoyaltyCardOrder.entries,
                    resources.getTextArray(R.array.sort_types_array), mOrder, mOrderDirection,
                    distanceSelected = localDistanceOrder, onDistanceSort = { setLocalDistanceSort(true) }) { order, direction ->
                    setLocalDistanceSort(false)
                    setSort(order, direction)
                    ListWidget().updateAll(this)
                }
                return true
            }
            R.id.action_manage_groups -> {
                startActivity(
                    Intent(applicationContext, ManageGroupsActivity::class.java)
                )
                return true
            }
            R.id.action_import_export -> {
                startActivity(
                    Intent(applicationContext, ImportExportActivity::class.java)
                )
                return true
            }
            R.id.action_about -> {
                startActivity(
                    Intent(applicationContext, AboutActivity::class.java)
                )
                return true
            }
        }

        return super.onOptionsItemSelected(inputItem)
    }

    private fun setSort(order: LoyaltyCardOrder, direction: LoyaltyCardOrderDirection) {
        // Update values
        mOrder = order
        mOrderDirection = direction

        // Store in Shared Preference to restore next app launch
        applicationContext.getSharedPreferences(
            getString(R.string.sharedpreference_sort),
            MODE_PRIVATE
        ).edit {
            putString(
                getString(R.string.sharedpreference_sort_order),
                order.name
            )
            putString(
                getString(R.string.sharedpreference_sort_direction),
                direction.name
            )
        }

        // Update card list
        updateLoyaltyCardList(false)
    }

    override fun onRowLongClicked(inputPosition: Int) {
        enableActionMode(inputPosition)
    }

    private fun enableActionMode(inputPosition: Int) {
        if (mCurrentActionMode == null) {
            mCurrentActionMode = startSupportActionMode(mCurrentActionModeCallback)
        }
        toggleSelection(inputPosition)
    }

    private fun scaleScreen() {
        val displayMetrics = DisplayMetrics()
        windowManager.defaultDisplay.getMetrics(displayMetrics)
        val screenHeight = displayMetrics.heightPixels
        val mediumSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            MEDIUM_SCALE_FACTOR_DIP.toFloat(),
            getResources().displayMetrics
        )
        val shouldScaleSmaller = screenHeight < mediumSizePx

        binding.include.welcomeIcon.visibility = if (shouldScaleSmaller) View.GONE else View.VISIBLE
    }

    private fun toggleSelection(inputPosition: Int) {
        mAdapter.toggleSelection(inputPosition)
        val count = mAdapter.selectedItemCount

        if (count == 0) {
            mCurrentActionMode!!.finish()
        } else {
            mCurrentActionMode!!.title = getResources().getQuantityString(
                R.plurals.selectedCardCount,
                count,
                count
            )

            val editItem = mCurrentActionMode!!.menu.findItem(R.id.action_edit)
            val duplicateItem = mCurrentActionMode!!.menu.findItem(R.id.action_duplicate)
            val archiveItem = mCurrentActionMode!!.menu.findItem(R.id.action_archive)
            val unarchiveItem = mCurrentActionMode!!.menu.findItem(R.id.action_unarchive)
            val starItem = mCurrentActionMode!!.menu.findItem(R.id.action_star)
            val unstarItem = mCurrentActionMode!!.menu.findItem(R.id.action_unstar)

            var hasStarred = false
            var hasUnstarred = false
            var hasArchived = false
            var hasUnarchived = false

            for (loyaltyCard in mAdapter.getSelectedItems()) {
                if (loyaltyCard.starStatus == 1) {
                    hasStarred = true
                } else {
                    hasUnstarred = true
                }

                if (loyaltyCard.archiveStatus == 1) {
                    hasArchived = true
                } else {
                    hasUnarchived = true
                }

                // We have all types, no need to keep checking
                if (hasStarred && hasUnstarred && hasArchived && hasUnarchived) {
                    break
                }
            }

            unarchiveItem.isVisible = hasArchived
            archiveItem.isVisible = hasUnarchived

            if (count == 1) {
                starItem.isVisible = !hasStarred
                unstarItem.isVisible = !hasUnstarred
                editItem.isVisible = true
                editItem.isEnabled = true
                duplicateItem.isVisible = true
                duplicateItem.isEnabled = true
            } else {
                starItem.isVisible = hasUnstarred
                unstarItem.isVisible = hasStarred

                editItem.isVisible = false
                editItem.isEnabled = false
                duplicateItem.isVisible = false
                duplicateItem.isEnabled = false
            }

            mCurrentActionMode!!.invalidate()
        }
    }


    override fun onRowClicked(inputPosition: Int) {
        if (mAdapter.selectedItemCount > 0) {
            enableActionMode(inputPosition)
        } else {
            // FIXME
            //
            // There is a really nasty edge case that can happen when someone taps a card but right
            // after it swipes (very small window, hard to reproduce). The cursor gets replaced and
            // may not have a card at the ID number that is returned from onRowClicked.
            //
            // The proper fix, obviously, would involve makes sure an onFling can't happen while a
            // click is being processed. Sadly, I have not yet found a way to make that possible.
            val loyaltyCard: LoyaltyCard
            try {
                loyaltyCard = mAdapter.getCard(inputPosition)
            } catch (e: CursorIndexOutOfBoundsException) {
                Log.w(TAG, "Prevented crash from tap + swipe on ID $inputPosition: $e")
                return
            }

            startActivity(
                Intent(this, LoyaltyCardViewActivity::class.java).apply {
                    action = ""
                    putExtras(Bundle().apply {
                        putInt(LoyaltyCardViewActivity.BUNDLE_ID, loyaltyCard.id)

                        val cardList = ArrayList<Int?>()
                        for (i in 0..<mAdapter.itemCount) {
                            cardList.add(mAdapter.getCard(i).id)
                        }

                        putIntegerArrayList(LoyaltyCardViewActivity.BUNDLE_CARDLIST, cardList)
                    })
                }
            )
        }
    }

    companion object {
        private const val TAG = "Catima"
        const val RESTART_ACTIVITY_INTENT: String = "restart_activity_intent"

        private const val MEDIUM_SCALE_FACTOR_DIP = 460
        const val STATE_SEARCH_QUERY: String = "SEARCH_QUERY"
    }
}
