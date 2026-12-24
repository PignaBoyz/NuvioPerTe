package com.nuvio.tv.ui.components.posteroptions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.data.local.TastePreferences
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TasteMark
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class TasteViewModel @Inject constructor(private val taste: TastePreferences) : ViewModel() {
    val marks: StateFlow<List<TasteMark>> =
        taste.marks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun toggle(item: MetaPreview, liked: Boolean) {
        viewModelScope.launch { taste.toggle(item, liked) }
    }
}
