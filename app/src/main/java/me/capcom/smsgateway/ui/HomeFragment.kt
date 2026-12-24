package me.capcom.smsgateway.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.text.toSpanned
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.data.entities.Message
import me.capcom.smsgateway.data.entities.MessageType
import me.capcom.smsgateway.databinding.FragmentHomeBinding
import me.capcom.smsgateway.databinding.ItemDashMessageBinding
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.vm.IncomingMessagesListViewModel
import me.capcom.smsgateway.modules.messages.vm.MessagesListViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.text.DateFormat
import java.util.Date
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.helpers.ThemeHelper
import me.capcom.smsgateway.modules.connection.ConnectionService
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.events.DeviceRegisteredEvent
import me.capcom.smsgateway.modules.localserver.LocalServerService
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.localserver.events.IPReceivedEvent
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.ui.dialogs.FirstStartDialogFragment
import me.capcom.smsgateway.ui.health.GatewayHealth
import me.capcom.smsgateway.ui.kuby.KubyController
import org.koin.android.ext.android.inject

class HomeFragment : Fragment() {

    private var registrationInFlight = false

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val settingsHelper: SettingsHelper by inject()
    private val localServerSettings: LocalServerSettings by inject()
    private val gatewaySettings: GatewaySettings by inject()
    private val connectionService: ConnectionService by inject()

    private val events: EventBus by inject()

    private val localServerSvc: LocalServerService by inject()
    private val gatewaySvc: GatewayService by inject()

    private val orchestratorSvc: OrchestratorService by inject()

    // The dashboard panel shows the same data as the full lists.
    private val outgoingViewModel: MessagesListViewModel by viewModel()
    private val incomingViewModel: IncomingMessagesListViewModel by viewModel()

    private var showIncoming = false

    // Short, squarish screen (a flip phone's cover): see [CompactMode].
    private var compact = false

    private var kuby: KubyController? = null
    private var needsFix = false

    // A short word in the bubble ("sent!") that gives way to the status again.
    private var bubbleFlash: Int? = null
    private val clearFlash = Runnable {
        bubbleFlash = null
        renderState()
    }

    // Last totals seen, to tell a new message from the first load.
    private var lastDelivered: Long? = null
    private var lastFailed: Long? = null
    private var lastIncoming: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setFragmentResultListener(FirstStartDialogFragment.REQUEST_KEY) { _, data ->
            when (FirstStartDialogFragment.getResult(data)) {
                FirstStartDialogFragment.Result.Canceled -> {
                    Toast.makeText(
                        requireContext(),
                        "Operation cancelled",
                        Toast.LENGTH_SHORT
                    )
                        .show()
                    return@setFragmentResultListener
                }

                FirstStartDialogFragment.Result.SignUp -> {
                    registerAndStart(GatewayService.RegistrationMode.Anonymous)
                }

                FirstStartDialogFragment.Result.SignIn -> {
                    registerAndStart(
                        GatewayService.RegistrationMode.WithCredentials(
                            FirstStartDialogFragment.getUsername(data),
                            FirstStartDialogFragment.getPassword(data),
                        )
                    )
                }

                FirstStartDialogFragment.Result.SignInByCode -> {
                    registerAndStart(
                        GatewayService.RegistrationMode.WithCode(
                            FirstStartDialogFragment.getCode(data)
                        )
                    )
                }
            }
        }
    }

    private fun registerAndStart(mode: GatewayService.RegistrationMode) {
        // Each registration creates a separate account and device, and the last response
        // wins, so a second request must not start while one is still in flight.
        if (registrationInFlight) {
            Log.d(javaClass.name, "Device registration already in progress")
            return
        }
        registrationInFlight = true
        setStartEnabled(false)

        lifecycleScope.launch {
            try {
                // Capture the application context up front: the fragment may be detached by
                // the time the network call returns, and requireContext() would then throw.
                val appContext = requireContext().applicationContext
                gatewaySvc.registerDevice(
                    appContext,
                    null,
                    mode
                )
                requestPermissionsAndStart()
            } catch (e: CancellationException) {
                // Lifecycle cancellation, not a registration failure: keep it propagating
                // instead of reporting it as an error.
                throw e
            } catch (e: Exception) {
                // `context` rather than `requireContext()`: the fragment may already be
                // detached, and requiring a context here would throw outside the handler.
                val ctx = context ?: return@launch
                Toast.makeText(
                    ctx,
                    "Failed to register device: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                registrationInFlight = false
                setStartEnabled(true)
            }
        }
    }

    private fun setStartEnabled(enabled: Boolean) {
        _binding?.toggleService?.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.5f
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.textLocalIP.movementMethod = LinkMovementMethod.getInstance()
        binding.textPublicIP.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalUsername.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalPassword.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalDeviceId.movementMethod = LinkMovementMethod.getInstance()
        binding.textRemoteDeviceId.movementMethod = LinkMovementMethod.getInstance()

        binding.switchAutostart.isChecked = settingsHelper.autostart

        binding.switchAutostart.setOnCheckedChangeListener { _, isChecked ->
            settingsHelper.autostart = isChecked
        }
        binding.switchUseRemoteServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != gatewaySettings.enabled) {
                restartRequiredNotification()
            }

            gatewaySettings.enabled = isChecked
            binding.layoutRemoteServer.isVisible = isChecked
            renderState()
        }
        binding.switchUseLocalServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != localServerSettings.enabled) {
                restartRequiredNotification()
            }

            localServerSettings.enabled = isChecked
            binding.layoutLocalServer.isVisible = isChecked
            renderState()
        }

        binding.toggleService.setOnClickListener {
            val isRunning = stateLiveData.value ?: false
            actionStart(!isRunning)
        }

        showIncoming = savedInstanceState?.getBoolean(KEY_SHOW_INCOMING) ?: false
        binding.tabOutgoing.setOnClickListener {
            showIncoming = false
            renderPanel()
        }
        binding.tabIncoming.setOnClickListener {
            showIncoming = true
            renderPanel()
        }
        binding.buttonFullList.setOnClickListener {
            (activity as? MainActivity)?.openMessages(showIncoming)
        }
        compact = CompactMode.isCompact(requireContext())
        if (compact) applyCompactLayout()
        kuby = KubyController(
            body = binding.kubyBody,
            image = binding.imageKuby,
            eyeLeft = binding.imageKubyEyeLeft,
            eyeRight = binding.imageKubyEyeRight,
            shadow = binding.imageKubyShadow,

        )
        // Kuby and the bubble lead to Quick Fix when something needs one.
        val onKubyTapped = View.OnClickListener {
            if (needsFix) (activity as? MainActivity)?.openQuickFix() else kuby?.celebrate()
        }
        binding.kubyBody.setOnClickListener(onKubyTapped)
        binding.textBubble.setOnClickListener(onKubyTapped)

        outgoingViewModel.totals.observe(viewLifecycleOwner) { totals ->
            if (totals != null) {
                val delivered = totals.sent + totals.delivered
                if (lastDelivered?.let { delivered > it } == true) flash(R.string.status_sent)
                lastDelivered = delivered

                GatewayHealth.recordFailedCount(requireContext(), totals.failed)
                if (lastFailed?.let { totals.failed > it } == true) flash(R.string.status_send_failed)
                lastFailed = totals.failed
                renderState()
            }
            if (!showIncoming) renderPanel()
        }
        outgoingViewModel.messages.observe(viewLifecycleOwner) {
            if (!showIncoming) renderPanel()
            renderCompact()
        }
        incomingViewModel.totals.observe(viewLifecycleOwner) { totals ->
            if (totals != null) {
                if (lastIncoming?.let { totals.total > it } == true) flash(R.string.status_new_text)
                lastIncoming = totals.total
            }
            if (showIncoming) renderPanel()
        }
        incomingViewModel.messages.observe(viewLifecycleOwner) {
            if (showIncoming) renderPanel()
            renderCompact()
        }
        renderPanel()
        renderCompact()

//        if (settingsHelper.autostart) {
//            actionStart(true)
//        }

        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Success> { event ->
                binding.textRemoteAddress.text = getString(R.string.address_is, event.server)

                binding.textRemoteUsername.movementMethod = LinkMovementMethod.getInstance()
                binding.textRemotePassword.movementMethod = LinkMovementMethod.getInstance()

                binding.textRemoteUsername.text = makeCopyableLink(
                    Html
                        .fromHtml(
                            "<a href>${event.login}</a>"
                        )
                )

                binding.textRemotePassword.text = when (event.password) {
                    null -> getString(R.string.password_hidden)
                    else -> makeCopyableLink(
                        Html
                            .fromHtml(
                                "<a href>${event.password}</a>"
                            )
                    )
                }

                // Set Cloud Server Device ID
                binding.textRemoteDeviceId.text = gatewaySettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Failure> { event ->
                binding.textRemoteAddress.text = getString(R.string.address_is, event.server)

                binding.textRemoteUsername.text = getString(R.string.not_registered)
                binding.textRemotePassword.text = getString(R.string.n_a)

                // Set Cloud Server Device ID (even for failure cases)
                binding.textRemoteDeviceId.text = gatewaySettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)

                Toast.makeText(
                    requireContext(),
                    getString(R.string.failed_to_register_device, event.reason),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<IPReceivedEvent> { event ->
                binding.textLocalUsername.text = makeCopyableLink(
                    Html.fromHtml(
                        "<a href>${localServerSettings.username}</a>"
                    )
                )
                binding.textLocalPassword.text = makeCopyableLink(
                    Html.fromHtml(
                        "<a href>${localServerSettings.password}</a>"
                    )
                )

                binding.textLocalIP.text = event.localIP?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            getString(
                                R.string.settings_local_address_is,
                                event.localIP,
                                localServerSettings.port
                            )
                        )
                    )

                } ?: getString(R.string.not_available)

                binding.textPublicIP.text = event.publicIP?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            getString(
                                R.string.settings_public_address_is,
                                event.publicIP,
                                localServerSettings.port
                            )
                        )
                    )
                } ?: getString(R.string.not_available)

                // Set Local Server Device ID
                binding.textLocalDeviceId.text = localServerSettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)
            }
        }

        stateLiveData.observe(viewLifecycleOwner) { renderState() }

        connectionService.status.observe(viewLifecycleOwner) { renderState() }

        renderState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHOW_INCOMING, showIncoming)
    }

    /**
     * On a short screen Dash shows three things only: Kuby, the status bubble, and
     * the newest incoming and outgoing message. The switch, the totals and the
     * connection details stay on the full view.
     */
    private fun applyCompactLayout() {
        val density = resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()

        binding.homeContent.apply {
            setPaddingRelative(paddingStart, px(8), paddingEnd, px(8))
            // Only Kuby with the bubble, and the two latest messages, stay.
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                child.isVisible = child === binding.kubyStage || child === binding.compactLatest
            }
        }
        binding.buttonTheme.apply {
            isVisible = true
            contentDescription = getString(
                if (ThemeHelper.isDark(context)) R.string.theme_switch_to_light
                else R.string.theme_switch_to_dark
            )
            setOnClickListener { ThemeHelper.toggle(context.applicationContext) }
        }
        // Kuby takes all the height the two message rows leave, whatever the screen is.
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitKuby() }
    }

    /** Sizes Kuby, its shadow and their stage to fill the space above the message rows. */
    private fun fitKuby() {
        val binding = _binding ?: return
        val density = binding.root.resources.displayMetrics.density
        val content = binding.homeContent
        val stageParams = binding.kubyStage.layoutParams as ViewGroup.MarginLayoutParams
        val latestParams = binding.compactLatest.layoutParams as ViewGroup.MarginLayoutParams

        val free = binding.root.height - content.paddingTop - content.paddingBottom -
                stageParams.topMargin - latestParams.topMargin - binding.compactLatest.height
        val stageHeight = free.coerceIn(
            (COMPACT_KUBY_MIN * STAGE_DP * density).toInt(),
            (COMPACT_KUBY_MAX * STAGE_DP * density).toInt(),
        )
        if (stageHeight == stageParams.height) return

        // The full view is a 264dp stage, a 204 x 212 Kuby 20dp down, and a 236 x 124 shadow.
        val scale = stageHeight / (STAGE_DP * density)
        fun px(dp: Int) = (dp * scale * density).toInt()
        binding.root.post {
            val b = _binding ?: return@post
            b.kubyStage.layoutParams = stageParams.apply { height = stageHeight }
            b.kubyBody.layoutParams = (b.kubyBody.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = px(204)
                height = px(212)
                topMargin = px(20)
            }
            b.imageKubyShadow.layoutParams = b.imageKubyShadow.layoutParams.apply {
                width = px(236)
                height = px(124)
            }
            kuby?.motionScale = scale
        }
    }

    /** The compact view's two rows: the newest incoming and the newest outgoing message. */
    private fun renderCompact() {
        val binding = _binding ?: return
        if (!compact) return

        val incoming = incomingViewModel.messages.value.orEmpty().firstOrNull()
        fillCompactRow(
            binding.compactIncoming,
            incoming = true,
            primary = incoming?.let { incomingPreview(it) }
                ?: getString(R.string.compact_none_incoming),
            meta = getString(R.string.incoming_messages) +
                    incoming?.let { "   ${it.sender}   ${formatDate(it.createdAt)}" }.orEmpty(),
        )
        val outgoing = outgoingViewModel.messages.value.orEmpty().firstOrNull()
        fillCompactRow(
            binding.compactOutgoing,
            incoming = false,
            primary = outgoing?.let { outgoingPreview(it) }
                ?: getString(R.string.compact_none_outgoing),
            meta = getString(R.string.outgoing_messages) +
                    outgoing?.let { "   ${it.state.name.uppercase()}   ${formatDate(it.createdAt)}" }.orEmpty(),
        )
    }

    private fun fillCompactRow(slot: ViewGroup, incoming: Boolean, primary: String, meta: String) {
        slot.removeAllViews()
        val row = ItemDashMessageBinding.inflate(layoutInflater, slot, true)
        row.textPrimary.text = primary
        row.textMeta.text = meta
        row.root.setOnClickListener {
            (activity as? MainActivity)?.openMessages(incoming)
        }
    }

    /**
     * The header, the switch, Kuby and the bubble all say the same thing:
     * is the gateway on, and can it reach anyone.
     */
    private fun renderState() {
        val binding = _binding ?: return
        val context = requireContext()

        val isRunning = stateLiveData.value ?: false
        val hasInternet = connectionService.status.value ?: true
        val useCloud = gatewaySettings.enabled
        val useLocal = localServerSettings.enabled
        // The local server answers on the phone's own network, so it does not need the internet.
        val isOnline = isRunning && (hasInternet || useLocal)

        binding.textServerMode.setText(
            when {
                useCloud && useLocal -> R.string.mode_both
                useCloud -> R.string.mode_cloud
                useLocal -> R.string.mode_local
                else -> R.string.mode_none
            }
        )

        // Switch: yellow with the knob at the end when on, grey with the knob at the start when off.
        binding.toggleKnobStart.isVisible = !isRunning
        binding.toggleKnobEnd.isVisible = isRunning
        binding.toggleTrack.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                context,
                if (isRunning) R.color.bwm_yellow else R.color.bwm_toggle_off
            )
        )
        binding.textToggle.setText(if (isRunning) R.string.toggle_on else R.string.toggle_off)
        binding.textToggle.setTextColor(
            ContextCompat.getColor(
                context,
                if (isRunning) R.color.bwm_on_yellow else R.color.bwm_on_purple
            )
        )
        binding.toggleService.contentDescription = getString(
            if (isRunning) R.string.toggle_turn_off else R.string.toggle_turn_on
        )

        // While the gateway is on, Kuby worries about anything that could stop it:
        // a missing permission, battery restrictions, blocked notifications,
        // no internet for the cloud server, or messages that failed since the last check.
        val noInternet = isRunning && useCloud && !hasInternet
        needsFix = isRunning && (
                noInternet
                        || GatewayHealth.setupIssues(context) > 0
                        || GatewayHealth.newFailures(context) > 0
                )

        val flash = bubbleFlash
        val bubbleText: Int
        val bubbleColor: Int
        val bubbleTextColor: Int
        when {
            !isRunning -> {
                bubbleText = R.string.status_offline
                bubbleColor = R.color.bwm_purple
                bubbleTextColor = R.color.bwm_on_purple
            }

            flash != null -> {
                bubbleText = flash
                val failed = flash == R.string.status_send_failed
                bubbleColor = if (failed) R.color.bwm_warn else R.color.bwm_yellow
                bubbleTextColor = if (failed) R.color.bwm_on_warn else R.color.bwm_on_yellow
            }

            needsFix -> {
                bubbleText = if (noInternet) R.string.status_no_internet else R.string.status_needs_fix
                bubbleColor = R.color.bwm_warn
                bubbleTextColor = R.color.bwm_on_warn
            }

            isOnline -> {
                bubbleText = R.string.status_online
                bubbleColor = R.color.bwm_yellow
                bubbleTextColor = R.color.bwm_on_yellow
            }

            else -> {
                bubbleText = R.string.status_offline
                bubbleColor = R.color.bwm_purple
                bubbleTextColor = R.color.bwm_on_purple
            }
        }
        binding.textBubble.setText(bubbleText)
        binding.textBubble.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(context, bubbleColor))
        binding.textBubble.setTextColor(ContextCompat.getColor(context, bubbleTextColor))

        binding.textConnectionStatus.apply {
            // The compact view leaves this to the bubble, which says "no internet" too.
            isVisible = noInternet && !compact
            setText(R.string.internet_connection_unavailable)
        }

        binding.kubyBody.contentDescription = getString(
            when {
                !isRunning -> R.string.kuby_offline_description
                needsFix -> R.string.kuby_worried_description
                else -> R.string.kuby_online_description
            }
        )
        kuby?.setMood(
            when {
                !isRunning -> KubyController.Mood.ASLEEP
                needsFix -> KubyController.Mood.WORRIED
                else -> KubyController.Mood.HAPPY
            }
        )
    }

    /** Shows a short word in the bubble and lets Kuby react, then returns to the status. */
    private fun flash(text: Int) {
        val binding = _binding ?: return
        bubbleFlash = text
        binding.root.removeCallbacks(clearFlash)
        binding.root.postDelayed(clearFlash, FLASH_MS)
        if (text != R.string.status_send_failed) kuby?.celebrate()
        renderState()
    }

    override fun onPause() {
        super.onPause()
        kuby?.stop()
        _binding?.root?.removeCallbacks(pixelShift)
    }

    // The compact view keeps the screen on, so the picture drifts a dp a minute to
    // spare an OLED: up to 4dp sideways and 3dp up or down, back where it began
    // after 48 minutes. The page padding is wider than the drift, so nothing is cut off.
    private var shiftStep = 0
    private val pixelShift = object : Runnable {
        override fun run() {
            val binding = _binding ?: return
            shiftStep++
            val density = binding.root.resources.displayMetrics.density
            binding.homeContent.translationX = triangle(shiftStep, 4) * density
            binding.homeContent.translationY = triangle(shiftStep, 3) * density
            binding.root.postDelayed(this, SHIFT_MS)
        }
    }

    /** 0, 1 … a, a-1 … -a, -a+1 … 0: a steady walk between -a and a. */
    private fun triangle(step: Int, amplitude: Int): Int {
        val p = step % (4 * amplitude)
        return when {
            p <= amplitude -> p
            p <= 3 * amplitude -> 2 * amplitude - p
            else -> p - 4 * amplitude
        }
    }

    /** The panel under Kuby: totals and the four latest messages of the chosen tab. */
    private fun renderPanel() {
        val binding = _binding ?: return

        binding.tabOutgoing.isSelected = !showIncoming
        binding.tabIncoming.isSelected = showIncoming

        val rows: List<Pair<String, String>>
        if (showIncoming) {
            val totals = incomingViewModel.totals.value
            binding.textTotal.text = getString(R.string.dash_total, totals?.total ?: 0L)
            binding.textStats.text = getString(
                R.string.dash_stats_incoming,
                totals?.dataSms ?: 0L,
                totals?.sms ?: 0L,
                totals?.mms ?: 0L,
            )
            rows = incomingViewModel.messages.value.orEmpty().take(LATEST_COUNT).map {
                incomingPreview(it) to "${it.sender}   ${formatDate(it.createdAt)}"
            }
            binding.textEmpty.setText(R.string.dash_empty_incoming)
        } else {
            val totals = outgoingViewModel.totals.value
            binding.textTotal.text = getString(R.string.dash_total, totals?.total ?: 0L)
            binding.textStats.text = getString(
                R.string.dash_stats_outgoing,
                totals?.sent ?: 0L,
                totals?.delivered ?: 0L,
                totals?.pending ?: 0L,
                totals?.failed ?: 0L,
            )
            rows = outgoingViewModel.messages.value.orEmpty().take(LATEST_COUNT).map {
                outgoingPreview(it) to "${it.state.name.uppercase()}   ${formatDate(it.createdAt)}"
            }
            binding.textEmpty.setText(R.string.dash_empty_outgoing)
        }

        binding.textEmpty.isVisible = rows.isEmpty()
        binding.listLatest.isVisible = rows.isNotEmpty()
        binding.listLatest.removeAllViews()
        rows.forEach { (primary, meta) ->
            val row = ItemDashMessageBinding.inflate(layoutInflater, binding.listLatest, false)
            row.textPrimary.text = primary
            row.textMeta.text = meta
            row.root.setOnClickListener {
                (activity as? MainActivity)?.openMessages(showIncoming)
            }
            binding.listLatest.addView(row.root)
        }
    }

    private fun incomingPreview(message: IncomingMessage): String {
        return message.contentPreview.ifBlank { getString(R.string.dash_mms_message) }
    }

    private fun outgoingPreview(message: Message): String {
        if (message.isEncrypted) return getString(R.string.dash_encrypted_message)

        // Stored content is JSON written by this app; treat anything unreadable as "no preview".
        val text = runCatching {
            when (message.type) {
                MessageType.Text -> message.textContent?.text
                MessageType.Data -> null
                MessageType.Mms -> message.mmsContent?.let { it.text ?: it.subject }
            }
        }.getOrNull()

        return text?.takeIf { it.isNotBlank() } ?: getString(
            when (message.type) {
                MessageType.Text -> R.string.dash_encrypted_message
                MessageType.Data -> R.string.dash_data_message
                MessageType.Mms -> R.string.dash_mms_message
            }
        )
    }

    private fun formatDate(timestamp: Long): String {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(timestamp))
    }

    private fun makeCopyableLink(source: Spanned): Spanned {
        val builder = SpannableStringBuilder(source)
        val spans = builder.getSpans(0, builder.length, URLSpan::class.java)
        for (span in spans) {
            val innerText = builder.subSequence(
                builder.getSpanStart(span),
                builder.getSpanEnd(span)
            ).toString()
            val clickableSpan = object : ClickableSpan() {

                override fun onClick(widget: View) {
                    val clipboard = requireContext().getSystemService(
                        Context.CLIPBOARD_SERVICE
                    ) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("", innerText))
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2)
                        Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT)
                            .show()
                }
            }
            builder.setSpan(
                clickableSpan,
                builder.getSpanStart(span),
                builder.getSpanEnd(span),
                builder.getSpanFlags(span)
            )
            builder.removeSpan(span)
        }

        return builder.toSpanned()
    }

    override fun onResume() {
        super.onResume()

        binding.switchUseRemoteServer.isChecked = gatewaySettings.enabled
        binding.switchUseLocalServer.isChecked = localServerSettings.enabled
        // Permissions and battery settings may have changed while the app was in the background.
        renderState()
        kuby?.start()
        if (compact) {
            binding.root.removeCallbacks(pixelShift)
            binding.root.postDelayed(pixelShift, SHIFT_MS)
        }
    }

    private fun actionStart(start: Boolean) {
        if (start) {
            if (registrationInFlight) {
                Log.d(javaClass.name, "Device registration already in progress")
                return
            }

            if (gatewaySettings.enabled
                && gatewaySettings.registrationInfo == null
            ) {
                cloudFirstStart()
                return
            }

            requestPermissionsAndStart()
        } else {
            stop()
        }
    }

    private fun cloudFirstStart() {
        FirstStartDialogFragment.newInstance()
            .show(parentFragmentManager, "signin")
    }

    private fun stop() {
        orchestratorSvc.stop(requireContext())
    }

    private fun start() {
        orchestratorSvc.start(requireContext().applicationContext, false)
    }

    private fun requestPermissionsAndStart() {
        val permissionsRequired =
            listOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_SMS,
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_MMS,
                Manifest.permission.READ_PHONE_NUMBERS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
            )
                .filterNotNull()
                .filter {
                    ContextCompat.checkSelfPermission(
                        requireContext(),
                        it
                    ) != PackageManager.PERMISSION_GRANTED
                }

        if (permissionsRequired.isEmpty()) {
            start()
            return
        }

        permissionsRequest.launch(permissionsRequired.toTypedArray())
    }

    private fun restartRequiredNotification() {
        if (this.stateLiveData.value != true) {
            return
        }

        Toast.makeText(
            requireContext(),
            getString(R.string.to_apply_the_changes_restart_the_app_using_the_button_below),
            Toast.LENGTH_SHORT
        ).show()
    }

    private val permissionsRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            // Permission is granted. Continue the action or workflow in your
            // app.
            Log.d(javaClass.name, "Permissions granted")
        } else {
            Toast.makeText(
                requireContext(),
                "Not all permissions granted, some features may not work",
                Toast.LENGTH_SHORT
            )
                .show()
        }

        start()
    }

    private val stateLiveData by lazy {
        object : MediatorLiveData<Boolean>() {
            private var gatewayStatus = false
            private var localServerStatus = false

            init {
                addSource(gatewaySvc.isActiveLiveData(requireContext())) {
                    gatewayStatus = it

                    value = gatewayStatus || localServerStatus
                }
                addSource(localServerSvc.isActiveLiveData(requireContext())) {
                    localServerStatus = it

                    value = gatewayStatus || localServerStatus
                }
            }
        }
    }

    override fun onDestroyView() {
        _binding?.root?.removeCallbacks(clearFlash)
        kuby?.stop()
        kuby = null
        bubbleFlash = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val KEY_SHOW_INCOMING = "dash.show_incoming"
        private const val LATEST_COUNT = 4
        private const val FLASH_MS = 2200L
        // Kuby in the compact view, next to the full view's size.
        private const val STAGE_DP = 264
        private const val COMPACT_KUBY_MIN = 0.5f
        private const val COMPACT_KUBY_MAX = 1.8f
        private const val SHIFT_MS = 60_000L

        @JvmStatic
        fun newInstance() =
            HomeFragment()
    }
}