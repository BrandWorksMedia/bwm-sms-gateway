package me.capcom.smsgateway

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.viewpager2.widget.ViewPager2
import me.capcom.smsgateway.databinding.ActivityMainBinding
import me.capcom.smsgateway.helpers.LocaleHelper
import me.capcom.smsgateway.helpers.ThemeHelper
import me.capcom.smsgateway.ui.CompactMode
import me.capcom.smsgateway.ui.HolderFragment
import me.capcom.smsgateway.ui.HomeFragment
import me.capcom.smsgateway.ui.LogsListFragment
import me.capcom.smsgateway.ui.settings.CloudServerSettingsFragment
import me.capcom.smsgateway.ui.settings.DeviceSettingsFragment
import me.capcom.smsgateway.ui.settings.InboxSettingsFragment
import me.capcom.smsgateway.ui.settings.LocalServerSettingsFragment
import me.capcom.smsgateway.ui.settings.MessagesSettingsFragment
import me.capcom.smsgateway.ui.settings.WebhookQueueDetailFragment
import me.capcom.smsgateway.ui.settings.WebhookQueueListFragment
import me.capcom.smsgateway.ui.settings.WebhooksListFragment
import me.capcom.smsgateway.ui.settings.WebhooksSettingsFragment
import me.capcom.smsgateway.ui.QuickFixFragment
import me.capcom.smsgateway.ui.SettingsFragment

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.viewPager.adapter = FragmentsAdapter(this)
        // Pages are reached from the bottom bar, not by swiping: the full
        // message list sits between Dash and Settings without a button of its own.
        binding.viewPager.isUserInputEnabled = false
        binding.viewPager.registerOnPageChangeCallback(object :
            ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                markCurrent(position)
            }
        })

        savedInstanceState?.getIntegerArrayList(KEY_SETTINGS_TRAIL)?.let { settingsTrail.addAll(it) }
        supportFragmentManager.registerFragmentLifecycleCallbacks(fragmentWatcher, true)
        supportFragmentManager.addOnBackStackChangedListener {
            // Going back shortens the trail.
            val depth = supportFragmentManager.backStackEntryCount
            while (settingsTrail.size > depth) settingsTrail.removeAt(settingsTrail.lastIndex)
            renderBreadcrumbsSoon()
        }

        binding.navDash.setOnClickListener { show(TAB_INDEX_HOME) }
        binding.navSettings.setOnClickListener { show(TAB_INDEX_SETTINGS) }
        binding.navQuickFix.setOnClickListener { show(TAB_INDEX_QUICK_FIX) }
        // The maker's mark opens the maker's site in the phone's default browser.
        binding.navLogo.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.bwm_website))))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.bwm_no_browser, Toast.LENGTH_SHORT).show()
            }
        }

        binding.buttonTheme.contentDescription = getString(
            if (ThemeHelper.isDark(this)) R.string.theme_switch_to_light
            else R.string.theme_switch_to_dark
        )
        binding.buttonTheme.setOnClickListener { ThemeHelper.toggle(applicationContext) }

        if (CompactMode.isCompact(this)) applyCompactLayout()

        markCurrent(binding.viewPager.currentItem)
        processIntent(intent)
    }

    /**
     * On a short screen (a flip phone's cover) the bottom bar is hidden: Dash shows
     * only Kuby, the status and the latest messages. Tapping a message or a worried
     * Kuby still opens its page, and the breadcrumbs at the top lead back to Dash.
     */
    private fun applyCompactLayout() {
        binding.navBar.isVisible = false
        // The cover works as a status display: the screen stays on for as long as the
        // app is showing there. Leaving the app, or unfolding the phone, lets it sleep again.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    /** Opens the full message list on its outgoing or incoming tab. */
    fun openMessages(incoming: Boolean) {
        supportFragmentManager.setFragmentResult(
            HolderFragment.REQUEST_SELECT_TAB,
            bundleOf(HolderFragment.KEY_INCOMING to incoming)
        )
        show(TAB_INDEX_MESSAGES)
    }

    /** Kuby sends people here when the gateway needs attention. */
    fun openQuickFix() {
        show(TAB_INDEX_QUICK_FIX)
    }

    private fun show(tabIndex: Int) {
        binding.viewPager.setCurrentItem(tabIndex, false)
    }

    private fun markCurrent(position: Int) {
        // The message list belongs to Dash, so Dash stays marked while it is open.
        binding.navDash.isSelected =
            position == TAB_INDEX_HOME || position == TAB_INDEX_MESSAGES
        binding.navSettings.isSelected = position == TAB_INDEX_SETTINGS
        binding.navQuickFix.isSelected = position == TAB_INDEX_QUICK_FIX
        renderBreadcrumbs()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntegerArrayList(KEY_SETTINGS_TRAIL, ArrayList(settingsTrail))
    }

    // Titles of the settings screens opened so far, outermost first.
    private val settingsTrail = ArrayList<Int>()

    private val renderBreadcrumbsTask = Runnable { renderBreadcrumbs() }

    private val fragmentWatcher = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
            val title = SETTINGS_SCREENS[f.javaClass]
            if (fm === supportFragmentManager && title != null) {
                // A settings screen sits as deep in the trail as it does in the back stack.
                val depth = fm.backStackEntryCount
                while (settingsTrail.isNotEmpty() && settingsTrail.size >= depth) {
                    settingsTrail.removeAt(settingsTrail.lastIndex)
                }
                settingsTrail.add(title)
            }
            renderBreadcrumbsSoon()
        }

        override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
            renderBreadcrumbsSoon()
        }
    }

    private fun renderBreadcrumbsSoon() {
        binding.root.removeCallbacks(renderBreadcrumbsTask)
        binding.root.post(renderBreadcrumbsTask)
    }

    private fun messagesHolder(): HolderFragment? =
        supportFragmentManager.fragments.firstOrNull { it is HolderFragment && it.isAdded } as? HolderFragment

    /** The trail at the top: every step but the last one is a link back. Dash has none. */
    private fun renderBreadcrumbs() {
        val crumbs = ArrayList<Pair<String, (() -> Unit)?>>()
        val page = binding.viewPager.currentItem

        if (page != TAB_INDEX_HOME) {
            crumbs += getString(R.string.nav_dash) to { show(TAB_INDEX_HOME) }
        }
        when (page) {
            TAB_INDEX_MESSAGES -> {
                val holder = messagesHolder()
                crumbs += getString(R.string.crumb_messages) to {
                    holder?.childFragmentManager?.popBackStack(
                        null, FragmentManager.POP_BACK_STACK_INCLUSIVE
                    )
                    Unit
                }
                if ((holder?.childFragmentManager?.backStackEntryCount ?: 0) > 0) {
                    crumbs += getString(R.string.crumb_message_details) to null
                }
            }

            TAB_INDEX_SETTINGS -> {
                crumbs += getString(R.string.nav_settings) to {
                    supportFragmentManager.popBackStack(
                        null, FragmentManager.POP_BACK_STACK_INCLUSIVE
                    )
                }
                settingsTrail.forEachIndexed { index, title ->
                    crumbs += getString(title) to {
                        repeat(settingsTrail.size - 1 - index) { supportFragmentManager.popBackStack() }
                    }
                }
            }

            TAB_INDEX_QUICK_FIX -> crumbs += getString(R.string.nav_quick_fix) to null
        }

        binding.breadcrumbBar.isVisible = crumbs.isNotEmpty()
        binding.buttonTheme.isVisible = page == TAB_INDEX_SETTINGS
        binding.breadcrumbs.removeAllViews()
        crumbs.forEachIndexed { index, (title, action) ->
            if (index > 0) binding.breadcrumbs.addView(crumbText(getString(R.string.crumb_separator), R.color.bwm_muted, 2))
            val isCurrent = index == crumbs.lastIndex
            val crumb = crumbText(title, if (isCurrent) R.color.bwm_ink else R.color.bwm_violet, 8)
            if (!isCurrent && action != null) {
                crumb.contentDescription = getString(R.string.crumb_go_to, title)
                crumb.isClickable = true
                crumb.isFocusable = true
                crumb.setOnClickListener { action() }
            }
            binding.breadcrumbs.addView(crumb)
        }
        // A long trail keeps its end, the current screen, in view.
        binding.breadcrumbScroll.post { binding.breadcrumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun crumbText(text: String, color: Int, paddingDp: Int): TextView {
        val padding = (paddingDp * resources.displayMetrics.density).toInt()
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(context, color))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setPadding(padding, 0, padding, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
    }

    private fun processIntent(intent: Intent) {
        val tabIndex = intent.getIntExtra(EXTRA_TAB_INDEX, TAB_INDEX_HOME)

        show(tabIndex)
    }

    class FragmentsAdapter(activity: AppCompatActivity) :
        androidx.viewpager2.adapter.FragmentStateAdapter(activity) {

        override fun getItemCount(): Int = 4

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                TAB_INDEX_HOME -> HomeFragment.newInstance()
                TAB_INDEX_MESSAGES -> HolderFragment.newInstance()
                TAB_INDEX_SETTINGS -> SettingsFragment.newInstance()
                else -> QuickFixFragment.newInstance()
            }
        }

    }

    companion object {
        const val TAB_INDEX_HOME = 0
        const val TAB_INDEX_MESSAGES = 1
        const val TAB_INDEX_SETTINGS = 2
        const val TAB_INDEX_QUICK_FIX = 3

        private const val EXTRA_TAB_INDEX = "tabIndex"
        private const val KEY_SETTINGS_TRAIL = "breadcrumbs.settings_trail"

        // The screens reached from Settings, and what the trail calls them.
        private val SETTINGS_SCREENS: Map<Class<out Fragment>, Int> = mapOf(
            DeviceSettingsFragment::class.java to R.string.crumb_device,
            LocalServerSettingsFragment::class.java to R.string.crumb_local_server,
            CloudServerSettingsFragment::class.java to R.string.crumb_cloud_server,
            MessagesSettingsFragment::class.java to R.string.crumb_messages,
            InboxSettingsFragment::class.java to R.string.crumb_inbox,
            WebhooksSettingsFragment::class.java to R.string.crumb_webhooks,
            WebhooksListFragment::class.java to R.string.crumb_webhook_list,
            WebhookQueueListFragment::class.java to R.string.crumb_webhook_queue,
            WebhookQueueDetailFragment::class.java to R.string.crumb_webhook_queue_item,
            LogsListFragment::class.java to R.string.crumb_logs,
        )

        fun starter(context: Context, tabIndex: Int): Intent {
            return Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_TAB_INDEX, tabIndex)
            }
        }
    }
}
