package com.nuvio.tv.ui.components.posteroptions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.data.local.TastePreferences
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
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

    val question: StateFlow<MetaPreview?> = taste.question

    fun ask(item: MetaPreview) {
        viewModelScope.launch { taste.ask(item) }
    }

    /** For screens that do not have the catalog entry of the title. */
    fun ask(id: String, imdbId: String?, type: String, name: String, genres: List<String>) = ask(
        MetaPreview(
            id = id, type = ContentType.fromString(type), rawType = type, name = name, poster = null,
            posterShape = PosterShape.POSTER, background = null, logo = null, description = null,
            releaseInfo = null, imdbRating = null, genres = genres, imdbId = imdbId
        )
    )

    /** [liked] is null when the question is skipped: the title simply stays watched. */
    fun answer(item: MetaPreview, liked: Boolean?) {
        taste.closeQuestion()
        if (liked != null) toggle(item, liked)
    }

    fun toggle(item: MetaPreview, liked: Boolean) {
        viewModelScope.launch { taste.toggle(item, liked) }
    }
}
