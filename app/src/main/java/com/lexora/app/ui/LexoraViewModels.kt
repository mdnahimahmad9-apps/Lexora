package com.lexora.app.ui

import android.app.Application
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lexora.app.data.LexoraEncryptedDataStore
import com.lexora.app.data.LexoraPrefs
import com.lexora.app.data.FinanceTx
import com.lexora.app.data.LuxuryTheme
import com.lexora.app.security.LexoraHardwareCrypto
import com.lexora.app.security.SecurityPosture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.compose.runtime.Immutable
import java.util.Calendar

@Immutable
data class FinanceDashboardState(
    val transactions: List<FinanceTx> = emptyList(),
    val todayIn: Double = 0.0,
    val todayOut: Double = 0.0,
    val todayNet: Double = 0.0,
    val dailyBudgetCap: Double = 0.0,
    val providerTotals: List<Pair<String, Double>> = emptyList()
)

class LexoraAppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = LexoraPrefs(app)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.syncFromLegacyIfNeeded(app, prefs.sp)
        }
    }

    val theme: StateFlow<LuxuryTheme> = LexoraEncryptedDataStore.observeTheme(app)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), prefs.luxuryTheme)

    val oledPureBlack: StateFlow<Boolean> = LexoraEncryptedDataStore.observeOledPureBlack(app)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), prefs.oledPureBlack)

    val appLanguage: StateFlow<String> = LexoraEncryptedDataStore.observeAppLanguage(app)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), prefs.appLanguage)

    fun setTheme(next: LuxuryTheme) {
        prefs.luxuryTheme = next
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveTheme(getApplication(), next)
        }
    }

    fun setOledPureBlack(enabled: Boolean) {
        prefs.oledPureBlack = enabled
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveOledPureBlack(getApplication(), enabled)
        }
    }

    fun toggleLanguage() {
        val next = if (appLanguage.value == "bn") "en" else "bn"
        prefs.appLanguage = next
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveAppLanguage(getApplication(), next)
        }
        syncSystemLocale(next)
    }

    // Keeps system surfaces (app shortcuts, widget picker, accessibility label) in the same language as the app.
    private fun syncSystemLocale(tag: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val lm = getApplication<Application>().getSystemService(LocaleManager::class.java) ?: return
            val wanted = LocaleList.forLanguageTags(tag)
            if (lm.applicationLocales != wanted) {
                lm.applicationLocales = wanted
            }
        }
    }
}

class FinanceVaultViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = LexoraPrefs(app)

    val dashboardState: StateFlow<FinanceDashboardState> = combine(
        prefs.observeFinanceTxsFlow(),
        LexoraEncryptedDataStore.observeDailyBudget(app)
    ) { txs, budgetCap ->
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val start = cal.timeInMillis
        var inAmt = 0.0
        var outAmt = 0.0
        val provMap = LinkedHashMap<String, Double>()
        for (tx in txs) {
            if (tx.time >= start) {
                if (tx.type == "IN") inAmt += tx.amount else outAmt += tx.amount
            }
            provMap[tx.provider] = (provMap[tx.provider] ?: 0.0) + tx.amount
        }
        val provSorted = provMap.entries.sortedByDescending { it.value }.map { it.key to it.value }
        FinanceDashboardState(
            transactions = txs,
            todayIn = inAmt,
            todayOut = outAmt,
            todayNet = inAmt - outAmt,
            dailyBudgetCap = budgetCap,
            providerTotals = provSorted
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), FinanceDashboardState())

    fun setDailyBudgetCap(limit: Double) {
        prefs.dailySpendBudgetLimit = limit
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveDailyBudget(getApplication(), limit)
        }
    }

    fun clearLedger() {
        viewModelScope.launch(Dispatchers.IO) {
            prefs.clearFinanceTxs()
        }
    }
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class HistorySearchViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = LexoraPrefs(app)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow("ALL")
    val selectedCategory: StateFlow<String> = _selectedCategory.asStateFlow()

    val allLogs: StateFlow<List<LexoraPrefs.LogEntry>> = prefs.observeLogsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val queriedLogs = _searchQuery
        .debounce(160L)
        .distinctUntilChanged()
        .flatMapLatest { q ->
            if (q.isBlank()) {
                allLogs
            } else {
                flow {
                    emit(prefs.searchOfflineLogs(q))
                }.flowOn(Dispatchers.IO)
            }
        }

    val filteredLogs: StateFlow<List<LexoraPrefs.LogEntry>> = combine(
        queriedLogs,
        _selectedCategory
    ) { list, cat ->
        list.filter { cat == "ALL" || it.categoryTag == cat }.take(40)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    fun updateSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun updateCategory(cat: String) {
        _selectedCategory.value = cat
    }

    fun clearAllLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            prefs.clearAllLogs()
        }
    }
}

class SecurityVaultViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = LexoraPrefs(app)

    val trustedPhone: StateFlow<String> = LexoraEncryptedDataStore.observeTrustedPhone(app)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), prefs.trustedPhoneNumber)

    val secretCode: StateFlow<String> = LexoraEncryptedDataStore.observeSecretCode(app)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), prefs.antiTheftSecretCode)

    private val _posture = MutableStateFlow(LexoraHardwareCrypto.inspectSecurityPosture(app))
    val posture: StateFlow<SecurityPosture> = _posture.asStateFlow()

    fun refreshPosture() {
        viewModelScope.launch(Dispatchers.IO) {
            _posture.value = LexoraHardwareCrypto.inspectSecurityPosture(getApplication())
        }
    }

    fun saveTrustedPhone(phone: String) {
        prefs.trustedPhoneNumber = phone
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveTrustedPhone(getApplication(), phone)
        }
    }

    fun saveSecretCode(code: String) {
        prefs.antiTheftSecretCode = code
        viewModelScope.launch(Dispatchers.IO) {
            LexoraEncryptedDataStore.saveSecretCode(getApplication(), code)
        }
    }
}
