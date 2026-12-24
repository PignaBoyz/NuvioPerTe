package com.nuvio.tv.domain.model

/** A title suggested by the AI and found in the catalogs. Stored as JSON, see [TasteMark]. */
data class AiPick(val item: MetaPreview, val reason: String)

data class AiPicks(val savedAt: Long, val picks: List<AiPick>)
