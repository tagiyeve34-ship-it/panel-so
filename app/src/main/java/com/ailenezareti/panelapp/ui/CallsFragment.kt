package com.ailenezareti.panelapp.ui

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.ailenezareti.panelapp.R
import com.ailenezareti.panelapp.api.ApiClient
import com.ailenezareti.panelapp.databinding.FragmentCallsBinding
import com.ailenezareti.panelapp.model.CallEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

class CallsFragment : Fragment(), Refreshable {

    private var _binding: FragmentCallsBinding? = null
    private val binding get() = _binding!!

    private var fromDate: String? = null
    private var toDate: String? = null
    private var callType: String = "all"
    private var selectedLimit: String = "100"
    private var loadJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCallsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.callsRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.callsRecycler.setHasFixedSize(false)

        setupDateFilters()
        setupTypeFilter()
        setupLimitFilter()
        setupActions()

        binding.swipeRefresh.setOnRefreshListener { refresh() }

        refresh()
    }

    private fun setupDateFilters() {
        binding.fromDateButton.setOnClickListener {
            showDatePicker(fromDate) { value ->
                fromDate = value
                binding.fromDateButton.text = displayDate(value)
            }
        }

        binding.toDateButton.setOnClickListener {
            showDatePicker(toDate) { value ->
                toDate = value
                binding.toDateButton.text = displayDate(value)
            }
        }
    }

    private fun setupTypeFilter() {
        binding.typeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            callType = when (checkedId) {
                R.id.typeIncoming -> "incoming"
                R.id.typeOutgoing -> "outgoing"
                R.id.typeMissed -> "missed"
                else -> "all"
            }
        }
    }

    private fun setupLimitFilter() {
        binding.limitToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedLimit = when (checkedId) {
                R.id.limit250 -> "250"
                R.id.limit500 -> "500"
                R.id.limitAll -> "all"
                else -> "100"
            }
        }
    }

    private fun setupActions() {
        binding.applyFilterButton.setOnClickListener {
            if (!validateDates()) return@setOnClickListener
            refresh()
        }

        binding.resetFilterButton.setOnClickListener {
            resetFilters()
            refresh()
        }

        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (validateDates()) refresh()
                true
            } else {
                false
            }
        }
    }

    private fun resetFilters() {
        fromDate = null
        toDate = null
        callType = "all"
        selectedLimit = "100"

        binding.searchInput.setText("")
        binding.fromDateButton.text = "Başlanğıc tarix"
        binding.toDateButton.text = "Son tarix"
        binding.typeToggle.check(R.id.typeAll)
        binding.limitToggle.check(R.id.limit100)
    }

    private fun validateDates(): Boolean {
        val from = fromDate
        val to = toDate
        if (from != null && to != null && from > to) {
            Toast.makeText(requireContext(), "Başlanğıc tarix son tarixdən böyük ola bilməz", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    override fun refresh() {
        val activity = activity as? MainActivity ?: return
        val child = activity.activeChild() ?: return

        loadJob?.cancel()
        setLoading(true)

        val search = binding.searchInput.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val limitMode = selectedLimit

        loadJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val collected = mutableListOf<CallEntry>()
                var total = 0

                if (limitMode == "all") {
                    var offset = 0
                    val pageSize = 500
                    var hasMore: Boolean

                    do {
                        val response = ApiClient.get(requireContext()).getCalls(
                            childId = child.id,
                            from = fromDate,
                            to = toDate,
                            type = callType,
                            search = search,
                            limit = pageSize,
                            offset = offset
                        )

                        if (!response.isSuccessful) {
                            throw IllegalStateException(response.errorBody()?.string() ?: "Server xətası")
                        }

                        val body = response.body() ?: break
                        collected.addAll(body.calls)
                        total = body.total
                        hasMore = body.has_more
                        offset += body.calls.size

                        // Server boş səhifə qaytarsa sonsuz dövrün qarşısını alır.
                        if (body.calls.isEmpty()) break
                    } while (hasMore)
                } else {
                    val limit = limitMode.toIntOrNull() ?: 100
                    val response = ApiClient.get(requireContext()).getCalls(
                        childId = child.id,
                        from = fromDate,
                        to = toDate,
                        type = callType,
                        search = search,
                        limit = limit,
                        offset = 0
                    )

                    if (!response.isSuccessful) {
                        throw IllegalStateException(response.errorBody()?.string() ?: "Server xətası")
                    }

                    val body = response.body()
                    if (body != null) {
                        collected.addAll(body.calls)
                        total = body.total
                    }
                }

                requireActivity().runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    setLoading(false)
                    binding.callsRecycler.adapter = CallsAdapter(collected)
                    binding.callsEmptyText.visibility = if (collected.isEmpty()) View.VISIBLE else View.GONE
                    binding.resultCountText.text = if (limitMode == "all") {
                        "${collected.size} qeyd göstərilir"
                    } else {
                        "${collected.size} / $total qeyd göstərilir"
                    }
                }
            } catch (e: Exception) {
                requireActivity().runOnUiThread {
                    if (_binding == null) return@runOnUiThread
                    setLoading(false)
                    Toast.makeText(
                        requireContext(),
                        e.message ?: "Zəng məlumatlarını yükləmək mümkün olmadı",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        if (_binding == null) return
        binding.swipeRefresh.isRefreshing = false
        binding.loadingProgress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.applyFilterButton.isEnabled = !loading
        binding.resetFilterButton.isEnabled = !loading
    }

    private fun showDatePicker(current: String?, onSelected: (String) -> Unit) {
        val calendar = Calendar.getInstance()

        if (!current.isNullOrBlank()) {
            val parts = current.split("-")
            if (parts.size == 3) {
                val year = parts[0].toIntOrNull()
                val month = parts[1].toIntOrNull()
                val day = parts[2].toIntOrNull()
                if (year != null && month != null && day != null) {
                    calendar.set(year, month - 1, day)
                }
            }
        }

        DatePickerDialog(
            requireContext(),
            { _, year, month, dayOfMonth ->
                onSelected(String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth))
            },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun displayDate(value: String): String {
        val parts = value.split("-")
        return if (parts.size == 3) "${parts[2]}.${parts[1]}.${parts[0]}" else value
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        loadJob = null
        _binding = null
        super.onDestroyView()
    }
}
