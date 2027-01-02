package com.fastmask.domain.model

enum class RowMetadataField {
    DOMAIN,
    STATE,
    TIME,
    NOTE;

    companion object {
        val DEFAULT: Set<RowMetadataField> = entries.toSet()

        /**
         * Serializes [fields] in canonical enum order as a comma-separated string.
         * An empty set serializes to `""` so storage can distinguish address-only mode
         * from an unset preference key (`null`).
         */
        fun serialize(fields: Set<RowMetadataField>): String =
            entries.filter { it in fields }.joinToString(",") { it.name }

        /**
         * Parses a stored preference value.
         *
         * - `null` (key never set) -> [DEFAULT] (all fields enabled)
         * - `""` or blank (explicitly cleared) -> empty set (address-only mode)
         * - comma-separated enum names -> matching fields in canonical order
         * - non-blank string containing only unknown tokens -> [DEFAULT]
         */
        fun parseStored(raw: String?): Set<RowMetadataField> {
            if (raw == null) return DEFAULT
            if (raw.isBlank()) return emptySet()
            val tokens = raw.split(',').mapTo(HashSet()) { it.trim() }
            val parsed = entries.filter { it.name in tokens }.toSet()
            return parsed.ifEmpty { DEFAULT }
        }
    }
}
