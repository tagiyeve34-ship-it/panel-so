package com.ailenezareti.panelapp.ui

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.ailenezareti.panelapp.R
import com.ailenezareti.panelapp.api.ApiClient
import com.ailenezareti.panelapp.databinding.FragmentHomeBinding
import com.ailenezareti.panelapp.model.LocationPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.*

class HomeFragment : Fragment(), Refreshable {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.swipeRefresh.setOnRefreshListener { refresh() }
        binding.openMapButton.setOnClickListener { (activity as? MainActivity)?.openLocationTab() }
        refresh()
    }

    override fun refresh() {
        val activity = activity as? MainActivity ?: return
        val child = activity.activeChild() ?: run { binding.swipeRefresh.isRefreshing = false; return }
        binding.lastSeenTime.text = child.name
        binding.statusText.text = "Yoxlanılır"

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val api = ApiClient.get(requireContext())
                val locResp = api.getLocations(child.id, "today")
                val alertsResp = api.getAlerts(child.id)
                val callsResp = api.getCalls(child.id, limit = 100)
                requireActivity().runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    binding.swipeRefresh.isRefreshing = false
                    val locations = locResp.body()?.locations ?: emptyList()
                    val alerts = alertsResp.body()?.alerts ?: emptyList()
                    val callsBody = callsResp.body()
                    val calls = callsBody?.calls ?: emptyList()
                    val latest = locations.firstOrNull()

                    updateStatus(latest)
                    binding.batteryStatText.text = latest?.battery_pct?.let { "$it%" } ?: "—"
                    binding.distanceStatText.text = String.format(Locale.US, "%.1f km", routeDistanceKm(locations.reversed()))
                    binding.todayCountText.text = (callsBody?.total ?: calls.size).toString()
                    binding.unreadAlertsText.text = alerts.count { it.is_read == 0 }.toString()

                    binding.lastSeenSub.text = if (latest != null) {
                        "Son GPS: ${fmtTime(latest.recorded_at)} · dəqiqlik ${latest.accuracy_m ?: "—"} m"
                    } else getString(R.string.no_data)

                    val feed = mutableListOf<ActivityItem>()
                    latest?.let { feed.add(ActivityItem(R.drawable.ic_map, "Yeni mövqe qeydə alındı", fmtTime(it.recorded_at))) }
                    alerts.take(3).forEach { feed.add(ActivityItem(R.drawable.ic_bell, it.message, fmtTime(it.created_at), R.color.amber, R.color.amberSoft)) }
                    calls.take(2).forEach {
                        val label = (it.contact_name ?: it.phone_number) + " · " + it.call_type
                        val missed = it.call_type == "missed"
                        feed.add(ActivityItem(R.drawable.ic_phone, label, fmtTime(it.occurred_at), if (missed) R.color.red else R.color.teal, if (missed) R.color.redSoft else R.color.tealSoft))
                    }
                    binding.activityRecycler.layoutManager = LinearLayoutManager(requireContext())
                    binding.activityRecycler.adapter = ActivityAdapter(feed)
                    binding.homeEmptyText.visibility = if (feed.isEmpty()) View.VISIBLE else View.GONE
                }
            } catch (_: Exception) {
                requireActivity().runOnUiThread { if (_binding != null) binding.swipeRefresh.isRefreshing = false }
            }
        }
    }

    private fun updateStatus(latest: LocationPoint?) {
        val mins = latest?.recorded_at?.let(::minutesAgo) ?: Long.MAX_VALUE
        val (label, color) = when {
            mins <= 5 -> "Canlı · ${mins.coerceAtLeast(0)} dəq əvvəl" to R.color.teal
            mins <= 30 -> "Gecikir · $mins dəq əvvəl" to R.color.amber
            else -> "Offline" to R.color.red
        }
        binding.statusText.text = label
        (binding.statusDot.background as? GradientDrawable)?.setColor(ContextCompat.getColor(requireContext(), color))
    }

    private fun minutesAgo(value: String): Long = try {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(clean(value))
        ((System.currentTimeMillis() - (date?.time ?: 0)) / 60000L).coerceAtLeast(0)
    } catch (_: Exception) { Long.MAX_VALUE }

    private fun fmtTime(value: String): String = try {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(clean(value))
        DateUtils.getRelativeTimeSpanString(date?.time ?: 0, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    } catch (_: Exception) { value }

    private fun routeDistanceKm(points: List<LocationPoint>): Double {
        var total = 0.0
        points.zipWithNext().forEach { (a, b) ->
            val aLat = a.latitude.toDoubleOrNull() ?: return@forEach
            val aLon = a.longitude.toDoubleOrNull() ?: return@forEach
            val bLat = b.latitude.toDoubleOrNull() ?: return@forEach
            val bLon = b.longitude.toDoubleOrNull() ?: return@forEach
            val d = haversine(aLat, aLon, bLat, bLon)
            if (d in 3.0..5000.0) total += d
        }
        return total / 1000.0
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    private fun clean(value: String) = value.replace("T", " ").replace("Z", "").substringBefore("+").take(19)

    override fun onDestroyView() { _binding = null; super.onDestroyView() }
}
