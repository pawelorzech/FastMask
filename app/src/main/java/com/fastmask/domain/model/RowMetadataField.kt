package com.fastmask.domain.model

enum class RowMetadataField {
    DOMAIN,
    STATE,
    TIME,
    NOTE;

    companion object {
        val DEFAULT: Set<RowMetadataField> = entries.toSet()

        fun encode(fields: Set<RowMetadataField>): String =
            entries.filter { it in fields }.joinToString(",") { it.name }

        /**
         * Distinguishes an unset preference (`null` -> [DEFAULT]) from an explicit empty
         * selection (blank string -> `emptySet()`, i.e. address-only mode). Non-blank values
         * with no recognized entries fall back safely to [DEFAULT].
         */
        fun fromStored(raw: String?): Set<RowMetadataField> {
            if (raw == null) return DEFAULT
            if (raw.isBlank()) return emptySet()
            val parsed = raw.split(',')
                .mapNotNull { token ->
                    val trimmed = token.trim()
                    entries.firstOrNull { it.name == trimmed }
                }
                .toSet()
            return parsed.ifEmpty { DEFAULT }
        }
    }
}
