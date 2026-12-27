package dev.welles.notes.core.model

import kotlinx.serialization.Serializable

/** What a preview card for the web page at [url] shows (`GET /api/link-preview`). [image] is an https URL. */
@Serializable
data class LinkPreview(val url: String, val title: String, val description: String? = null, val image: String? = null, val site: String)
