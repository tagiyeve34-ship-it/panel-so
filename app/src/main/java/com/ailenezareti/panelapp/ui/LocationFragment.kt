package com.ailenezareti.panelapp.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.preference.PreferenceManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.ailenezareti.panelapp.R
import com.ailenezareti.panelapp.api.ApiClient
import com.ailenezareti.panelapp.databinding.FragmentLocationBinding
import com.ailenezareti.panelapp.model.LocationPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

class LocationFragment : Fragment(), Refreshable {

    companion object {
        private const val ARG_TARGET_LAT = "target_lat"
        private const val ARG_TARGET_LON = "target_lon"
        private const val ARG_TARGET_TIME = "target_time"

        fun newInstance(lat: Double, lon: Double, recordedAt: String) = LocationFragment().apply {
            arguments = Bundle().apply {
                putDouble(ARG_TARGET_LAT, lat)
                putDouble(ARG_TARGET_LON, lon)
                putString(ARG_TARGET_TIME, recordedAt)
            }
        }
    }

    private var _binding: FragmentLocationBinding? = null
    private val binding get() = _binding!!

    private var currentRange = "3h"
    private var customFrom: String? = null
    private var customTo: String? = null
    private var chronologicalPoints: List<LocationPoint> = emptyList()
    private var playbackMarker: Marker? = null
    private var selectedPoint: LocationPoint? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Configuration.getInstance().load(
            requireContext(),
            PreferenceManager.getDefaultSharedPreferences(requireContext())
        )
        Configuration.getInstance().userAgentValue = requireContext().packageName
        Configuration.getInstance().osmdroidBasePath = requireContext().cacheDir
        Configuration.getInstance().osmdroidTileCache = java.io.File(requireContext().cacheDir, "osmdroid_tiles")

        _binding = FragmentLocationBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.mapView.setTileSource(TileSourceFactory.MAPNIK)
        binding.mapView.setMultiTouchControls(true)
        binding.mapView.controller.setZoom(14.0)

        val ranges = listOf(
            "3h" to "3 saat",
            "6h" to "6 saat",
            "today" to "Bugün",
            "3d" to "3 gün",
            "7d" to "7 gün",
            "all" to "Hamısı"
        )

        binding.rangeRecycler.layoutManager = LinearLayoutManager(
            requireContext(),
            LinearLayoutManager.HORIZONTAL,
            false
        )
        binding.rangeRecycler.adapter = RangeAdapter(ranges, currentRange) { key ->
            currentRange = key
            customFrom = null
            customTo = null
            binding.customRangeButton.text = "Tarix və saat seç"
            loadLocations()
        }

        binding.customRangeButton.setOnClickListener { chooseCustomRange() }
        binding.recenterFab.setOnClickListener { recenter() }

        binding.timeSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (chronologicalPoints.isEmpty()) return
                val index = progress.coerceIn(0, chronologicalPoints.lastIndex)
                focusTimelinePoint(chronologicalPoints[index], fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        // Son/seçilmiş koordinatı bir toxunuşla telefondakı Google Maps-də aç.
        binding.openGoogleMapsButton.setOnClickListener {
            selectedPoint?.let { openInGoogleMaps(it) }
        }

        refresh()
    }

    override fun refresh() = loadLocations()

    private fun loadLocations() {
        val child = (activity as? MainActivity)?.activeChild() ?: return

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val response = ApiClient.get(requireContext()).getLocations(
                    child.id,
                    if (customFrom != null) "custom" else currentRange,
                    customFrom,
                    customTo
                )

                requireActivity().runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    drawRoute(response.body()?.locations ?: emptyList())
                }
            } catch (_: Exception) {
                requireActivity().runOnUiThread {
                    if (_binding != null) binding.locationEmptyText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun drawRoute(pointsNewestFirst: List<LocationPoint>) {
        binding.mapView.overlays.clear()
        playbackMarker = null

        val empty = pointsNewestFirst.isEmpty()
        binding.locationEmptyText.visibility = if (empty) View.VISIBLE else View.GONE
        binding.locationInfoCard.visibility = if (empty) View.GONE else View.VISIBLE
        binding.timelineCard.visibility = if (pointsNewestFirst.size > 1) View.VISIBLE else View.GONE

        if (empty) {
            binding.lastUpdateText.text = "Son yenilənmə: məlumat yoxdur"
            binding.routeSummaryText.text = "0 km · 0 dayanacaq"
            chronologicalPoints = emptyList()
            selectedPoint = null
            binding.mapView.invalidate()
            return
        }

        chronologicalPoints = pointsNewestFirst.reversed()
        val latest = pointsNewestFirst.first()
        selectedPoint = latest
        val latestGeo = geoPoint(latest) ?: return
        val childName = (activity as? MainActivity)?.activeChild()?.name.orEmpty()

        binding.locationAvatar.text = childName.take(1).uppercase().ifBlank { "U" }
        binding.lastUpdateText.text = "${statusLabel(latest.recorded_at)} · ${formatTime(latest.recorded_at)}"
        setMapStatusColor(latest.recorded_at)
        updateInfoCard(latest, "Son mövqe")

        val valid = chronologicalPoints.mapNotNull { point ->
            geoPoint(point)?.let { geo -> geo to point }
        }

        if (valid.size > 1) {
            binding.mapView.overlays.add(
                Polyline().apply {
                    setPoints(valid.map { it.first })
                    outlinePaint.color = Color.parseColor("#2E6F6B")
                    outlinePaint.strokeWidth = 6f
                    outlinePaint.alpha = 215
                }
            )
        }

        // Keçmiş nöqtələr xəritəni doldurmasın deyə hər 8-ci nöqtə göstərilir.
        // Hər görünən nöqtəyə toxunanda həmin koordinat Google Maps-də açılır.
        valid.dropLast(1).filterIndexed { index, _ -> index % 8 == 0 }.forEach { (geo, point) ->
            val marker = Marker(binding.mapView).apply {
                position = geo
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = ContextCompat.getDrawable(requireContext(), R.drawable.map_dot)
                title = formatRecordedAt(point.recorded_at)
                setOnMarkerClickListener { _, _ ->
                    selectedPoint = point
                    updateInfoCard(point, "Seçilmiş nöqtə")
                    openInGoogleMaps(point)
                    true
                }
            }
            binding.mapView.overlays.add(marker)
        }

        val stops = detectStops(chronologicalPoints)
        stops.forEachIndexed { index, stop ->
            val marker = Marker(binding.mapView).apply {
                position = stop.position
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = ContextCompat.getDrawable(requireContext(), R.drawable.map_dot)
                title = "Dayanacaq ${index + 1} · ${stop.minutes} dəq"
                setOnMarkerClickListener { _, _ ->
                    openCoordinateInGoogleMaps(stop.position.latitude, stop.position.longitude)
                    true
                }
            }
            binding.mapView.overlays.add(marker)
        }

        val latestMarker = Marker(binding.mapView).apply {
            position = latestGeo
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            icon = ContextCompat.getDrawable(requireContext(), R.drawable.map_pin)
            title = childName.ifBlank { "Son mövqe" }
            snippet = formatRecordedAt(latest.recorded_at)
            setOnMarkerClickListener { _, _ ->
                selectedPoint = latest
                updateInfoCard(latest, "Son mövqe")
                openInGoogleMaps(latest)
                true
            }
        }
        binding.mapView.overlays.add(latestMarker)

        val distanceKm = routeDistanceKm(chronologicalPoints)
        binding.routeSummaryText.text = String.format(
            Locale.US,
            "%.1f km · %d dayanacaq",
            distanceKm,
            stops.size
        )

        binding.timeSeekBar.max = (chronologicalPoints.size - 1).coerceAtLeast(1)
        binding.timeSeekBar.progress = chronologicalPoints.lastIndex.coerceAtLeast(0)
        binding.timelineText.text = "Vaxt: ${formatRecordedAt(latest.recorded_at)}"

        binding.mapView.invalidate()
        if (!focusNotificationTarget()) recenter()
    }

    private fun focusTimelinePoint(point: LocationPoint, animate: Boolean) {
        val geo = geoPoint(point) ?: return

        playbackMarker?.let { binding.mapView.overlays.remove(it) }
        playbackMarker = Marker(binding.mapView).apply {
            position = geo
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            icon = ContextCompat.getDrawable(requireContext(), R.drawable.map_pin)
            title = "Seçilmiş vaxt"
            snippet = formatRecordedAt(point.recorded_at)
            setOnMarkerClickListener { _, _ ->
                openInGoogleMaps(point)
                true
            }
        }
        binding.mapView.overlays.add(playbackMarker)

        selectedPoint = point
        binding.timelineText.text = "Vaxt: ${formatRecordedAt(point.recorded_at)}"
        updateInfoCard(point, "Seçilmiş nöqtə")

        if (animate) {
            binding.mapView.controller.animateTo(geo)
            binding.mapView.controller.setZoom(16.5)
        }
        binding.mapView.invalidate()
    }

    private fun updateInfoCard(point: LocationPoint, title: String) {
        selectedPoint = point
        binding.locationTitleText.text = title
        binding.locationTimeText.text = formatRecordedAt(point.recorded_at)
        binding.batteryText.text = point.battery_pct?.let { "$it%" } ?: "—"
        binding.accuracyText.text = point.accuracy_m?.let {
            "GPS dəqiqliyi: ${formatAccuracy(it)} m"
        } ?: "GPS dəqiqliyi: —"
    }

    private fun openInGoogleMaps(point: LocationPoint) {
        val lat = point.latitude.toDoubleOrNull() ?: return
        val lon = point.longitude.toDoubleOrNull() ?: return
        openCoordinateInGoogleMaps(lat, lon)
    }

    private fun openCoordinateInGoogleMaps(lat: Double, lon: Double) {
        val geoUri = Uri.parse("geo:$lat,$lon?q=$lat,$lon")

        // Əvvəlcə məhz Google Maps tətbiqini açmağa çalışırıq.
        val googleMapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            setPackage("com.google.android.apps.maps")
        }

        try {
            startActivity(googleMapsIntent)
            return
        } catch (_: ActivityNotFoundException) {
            // Google Maps quraşdırılmayıbsa digər xəritə tətbiqinə keç.
        } catch (_: Exception) {
        }

        try {
            startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: Exception) {
            // Son variant: brauzerdə Google Maps koordinat axtarışını aç.
            try {
                val webUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lon")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(requireContext(), "Xəritə tətbiqi tapılmadı", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun recenter() {
        val points = chronologicalPoints.mapNotNull { geoPoint(it) }
        if (points.isEmpty()) return

        if (points.size == 1) {
            binding.mapView.controller.setCenter(points.first())
            binding.mapView.controller.setZoom(17.0)
            return
        }

        val box = BoundingBox.fromGeoPoints(points)
        binding.mapView.post {
            try {
                binding.mapView.zoomToBoundingBox(box, true, 90)
            } catch (_: Exception) {
            }
        }
    }

    private fun chooseCustomRange() {
        pickDateTime { from ->
            pickDateTime { to ->
                if (to < from) {
                    Toast.makeText(requireContext(), "Son tarix başlanğıc tarixdən əvvəl ola bilməz", Toast.LENGTH_SHORT).show()
                } else {
                    customFrom = from
                    customTo = to
                    binding.customRangeButton.text = "${from.take(16)} → ${to.take(16)}"
                    loadLocations()
                }
            }
        }
    }

    private fun pickDateTime(done: (String) -> Unit) {
        val cal = Calendar.getInstance()
        DatePickerDialog(
            requireContext(),
            { _, year, month, day ->
                TimePickerDialog(
                    requireContext(),
                    { _, hour, minute ->
                        done(
                            String.format(
                                Locale.US,
                                "%04d-%02d-%02d %02d:%02d:00",
                                year,
                                month + 1,
                                day,
                                hour,
                                minute
                            )
                        )
                    },
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                    true
                ).show()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun routeDistanceKm(points: List<LocationPoint>): Double {
        var meters = 0f
        for (i in 1 until points.size) {
            val a = geoPoint(points[i - 1]) ?: continue
            val b = geoPoint(points[i]) ?: continue
            val out = FloatArray(1)
            Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, out)
            // Böyük GPS sıçrayışlarını marşrut məsafəsinə qatma.
            if (out[0] < 2000) meters += out[0]
        }
        return meters / 1000.0
    }

    private data class StopInfo(val position: GeoPoint, val minutes: Long)

    private fun detectStops(data: List<LocationPoint>): List<StopInfo> {
        val result = mutableListOf<StopInfo>()
        var start = 0

        while (start < data.size - 1) {
            val first = geoPoint(data[start])
            if (first == null) {
                start++
                continue
            }

            var end = start + 1
            while (end < data.size) {
                val p = geoPoint(data[end]) ?: break
                val out = FloatArray(1)
                Location.distanceBetween(
                    first.latitude,
                    first.longitude,
                    p.latitude,
                    p.longitude,
                    out
                )
                if (out[0] > 120) break
                end++
            }

            val last = (end - 1).coerceAtLeast(start)
            val minutes = (parseMillis(data[last].recorded_at) - parseMillis(data[start].recorded_at)) / 60000L
            if (minutes >= 10) result.add(StopInfo(first, minutes))
            start = maxOf(end, start + 1)
        }

        return result
    }

    private fun geoPoint(point: LocationPoint): GeoPoint? {
        val lat = point.latitude.toDoubleOrNull() ?: return null
        val lon = point.longitude.toDoubleOrNull() ?: return null
        return GeoPoint(lat, lon)
    }

    private fun setMapStatusColor(value: String) {
        val color = when {
            ageMinutes(value) <= 5 -> R.color.teal
            ageMinutes(value) <= 30 -> R.color.amber
            else -> R.color.red
        }
        binding.mapStatusDot.backgroundTintList = ContextCompat.getColorStateList(requireContext(), color)
    }

    private fun statusLabel(value: String): String {
        val age = ageMinutes(value)
        return when {
            age <= 5 -> "Canlı"
            age <= 30 -> "Gecikir"
            else -> "Offline"
        }
    }

    private fun formatAccuracy(value: String): String {
        return value.toDoubleOrNull()?.roundToInt()?.toString() ?: value
    }

    private fun formatTime(value: String): String {
        val clean = formatRecordedAt(value)
        return if (clean.length >= 16) clean.substring(11, 16) else clean
    }

    private fun formatRecordedAt(value: String): String {
        return value.replace("T", " ").replace("Z", "").substringBefore("+").take(19)
    }

    private fun parseMillis(value: String): Long {
        return try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .parse(formatRecordedAt(value))?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun ageMinutes(value: String): Long {
        val time = parseMillis(value)
        if (time <= 0L) return Long.MAX_VALUE
        return ((System.currentTimeMillis() - time) / 60000L).coerceAtLeast(0L)
    }

    private fun focusNotificationTarget(): Boolean {
        val args = arguments ?: return false
        if (!args.containsKey(ARG_TARGET_LAT) || !args.containsKey(ARG_TARGET_LON)) return false

        val lat = args.getDouble(ARG_TARGET_LAT, Double.NaN)
        val lon = args.getDouble(ARG_TARGET_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return false

        val target = GeoPoint(lat, lon)
        binding.mapView.controller.setCenter(target)
        binding.mapView.controller.setZoom(18.0)

        args.remove(ARG_TARGET_LAT)
        args.remove(ARG_TARGET_LON)
        args.remove(ARG_TARGET_TIME)
        return true
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        binding.mapView.overlays.clear()
        _binding = null
        super.onDestroyView()
    }
}
