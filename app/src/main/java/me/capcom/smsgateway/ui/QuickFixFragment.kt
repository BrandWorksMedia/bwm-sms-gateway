package me.capcom.smsgateway.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentQuickFixBinding
import me.capcom.smsgateway.databinding.ItemCheckBinding
import me.capcom.smsgateway.modules.connection.ConnectionService
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerService
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.ui.health.GatewayHealth
import org.koin.android.ext.android.inject

/**
 * Quick fix: checks what the gateway needs in order to run, and restarts it.
 * It reads state and opens system settings; it never deletes anything.
 */
class QuickFixFragment : Fragment() {

    private var _binding: FragmentQuickFixBinding? = null
    private val binding get() = _binding!!

    private val gatewaySettings: GatewaySettings by inject()
    private val connectionService: ConnectionService by inject()
    private val gatewaySvc: GatewayService by inject()
    private val localServerSvc: LocalServerService by inject()
    private val orchestratorSvc: OrchestratorService by inject()

    private var gatewayActive = false
    private var localServerActive = false
    private var restarting = false

    private class Check(
        val label: String,
        val ok: Boolean,
        val detail: String,
        val fix: (() -> Unit)? = null,
    )

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentQuickFixBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        gatewaySvc.isActiveLiveData(requireContext()).observe(viewLifecycleOwner) {
            gatewayActive = it
            render()
        }
        localServerSvc.isActiveLiveData(requireContext()).observe(viewLifecycleOwner) {
            localServerActive = it
            render()
        }
        connectionService.status.observe(viewLifecycleOwner) { render() }

        binding.buttonRun.setOnClickListener { render() }
        binding.buttonRestart.setOnClickListener { restart() }
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed while the user was in the system screens.
        render()
    }

    override fun onPause() {
        super.onPause()
        // The failures listed here have now been seen, so Kuby can stop worrying about them.
        context?.let { GatewayHealth.markFailuresSeen(it) }
    }

    private fun render() {
        val binding = _binding ?: return
        val checks = runChecks()
        val failed = checks.count { !it.ok }

        binding.textSummary.text = if (failed == 0) {
            getString(R.string.quickfix_summary_ok)
        } else {
            getString(R.string.quickfix_summary_issues, failed, checks.size)
        }

        binding.listChecks.removeAllViews()
        checks.forEach { check ->
            val row = ItemCheckBinding.inflate(layoutInflater, binding.listChecks, false)
            row.textLabel.text = check.label
            row.textDetail.text = check.detail
            row.textStatus.setText(
                if (check.ok) R.string.quickfix_ok else R.string.quickfix_needs_fix
            )
            row.textStatus.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (check.ok) R.color.bwm_ok else R.color.bwm_attention
                )
            )
            val fix = check.fix
            if (!check.ok && fix != null) {
                row.root.setOnClickListener { fix() }
            } else {
                row.root.isClickable = false
            }
            binding.listChecks.addView(row.root)
        }
    }

    private fun runChecks(): List<Check> {
        val context = requireContext()

        val running = gatewayActive || localServerActive
        val internet = connectionService.status.value ?: true
        val missing = GatewayHealth.missingPermissions(context)
        val batteryOk = GatewayHealth.isBatteryUnrestricted(context)
        val newFailures = GatewayHealth.newFailures(context)
        val notificationsOk = GatewayHealth.areNotificationsAllowed(context)

        return listOf(
            Check(
                getString(R.string.quickfix_check_service),
                running,
                getString(
                    if (running) R.string.quickfix_check_service_ok
                    else R.string.quickfix_check_service_bad
                ),
            ),
            Check(
                getString(R.string.quickfix_check_internet),
                internet,
                getString(
                    if (internet) R.string.quickfix_check_internet_ok
                    else R.string.quickfix_check_internet_bad
                ),
                fix = { open(Intent(Settings.ACTION_WIRELESS_SETTINGS)) },
            ),
            Check(
                getString(R.string.quickfix_check_permissions),
                missing.isEmpty(),
                if (missing.isEmpty()) getString(R.string.quickfix_check_permissions_ok)
                else getString(
                    R.string.quickfix_check_permissions_bad,
                    missing.joinToString { it.substringAfterLast('.') }
                ),
                fix = ::openAppSettings,
            ),
            Check(
                getString(R.string.quickfix_check_battery),
                batteryOk,
                getString(
                    if (batteryOk) R.string.quickfix_check_battery_ok
                    else R.string.quickfix_check_battery_bad
                ),
                fix = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                },
            ),
            Check(
                getString(R.string.quickfix_check_notifications),
                notificationsOk,
                getString(
                    if (notificationsOk) R.string.quickfix_check_notifications_ok
                    else R.string.quickfix_check_notifications_bad
                ),
                fix = ::openAppSettings,
            ),
            Check(
                getString(R.string.quickfix_check_failed),
                newFailures == 0L,
                if (newFailures == 0L) getString(R.string.quickfix_check_failed_ok)
                else getString(R.string.quickfix_check_failed_bad, newFailures),
                fix = { (activity as? MainActivity)?.openMessages(false) },
            ),
        )
    }

    private fun openAppSettings() {
        open(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${requireContext().packageName}")
            }
        )
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // Some phones leave a settings screen out; the general one always exists.
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun restart() {
        if (restarting) return

        // The cloud server needs a signed-in device, and signing in happens on Dash.
        if (gatewaySettings.enabled && gatewaySettings.registrationInfo == null) {
            Toast.makeText(
                requireContext(),
                R.string.quickfix_not_registered,
                Toast.LENGTH_LONG
            ).show()
            return
        }

        restarting = true
        binding.buttonRestart.isEnabled = false
        binding.buttonRestart.setText(R.string.quickfix_restarting)

        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                orchestratorSvc.stop(appContext)
                // Give the services a moment to shut down before starting them again.
                delay(RESTART_PAUSE_MS)
                orchestratorSvc.start(appContext, false)
                Toast.makeText(appContext, R.string.quickfix_restarted, Toast.LENGTH_SHORT).show()
            } finally {
                restarting = false
                _binding?.buttonRestart?.apply {
                    isEnabled = true
                    setText(R.string.quickfix_restart)
                }
                render()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val RESTART_PAUSE_MS = 1500L

        fun newInstance() = QuickFixFragment()
    }
}
