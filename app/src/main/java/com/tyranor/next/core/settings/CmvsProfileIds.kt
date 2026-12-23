package com.tyranor.next.core.settings

/** Upstream reassigned miharu to the 2006 release. Keep old saves of the setting unambiguous. */
internal object CmvsProfileIds {
    fun fromStored(id: String?): String? = when (id) {
        "miharu" -> "miharu_arumibako"
        "aruto" -> "aruto_arumibako"
        "miharu_2006" -> "miharu"
        else -> id
    }

    fun toStored(id: String?): String? = if (id == "miharu") "miharu_2006" else id
}
