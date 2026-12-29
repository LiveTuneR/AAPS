package app.aaps.plugins.source.sibionics.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

/** Local pairing state and durable history cursor. Never transfer either to another phone. */
enum class SibionicsRegistryKey(
    override val key: String,
    override val defaultValue: String = "",
    override val exportable: Boolean = false,
) : StringNonPreferenceKey {

    State("sibionics_registry_state_v1"),
}
