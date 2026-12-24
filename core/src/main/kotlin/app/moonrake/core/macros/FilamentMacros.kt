package app.moonrake.core.macros

import app.moonrake.core.model.PrinterInfo

/** The printer's own macros for changing filament, under the names in common use. */
data class FilamentMacros(val load: Macro?, val unload: Macro?) {
    companion object {
        private val LOAD = listOf("LOAD_FILAMENT", "FILAMENT_LOAD", "M701")
        private val UNLOAD = listOf("UNLOAD_FILAMENT", "FILAMENT_UNLOAD", "M702")
        private val HEAT = setOf("TEMP", "TEMPERATURE", "HOTEND_TEMP", "NOZZLE_TEMP", "EXTRUDER_TEMP", "HOTEND", "NOZZLE", "EXTRUDER", "S")

        fun of(info: PrinterInfo) = FilamentMacros(LOAD.firstNotNullOfOrNull { info.macro(it) }, UNLOAD.firstNotNullOfOrNull { info.macro(it) })

        /**
         * The parameter that says how hot the nozzle should be, if the macro takes one. Its default has to look like a
         * temperature, because names such as EXTRUDER are also used for the number of a tool.
         */
        fun heat(macro: Macro): MacroParam? = macro.params.firstOrNull { p ->
            val default = p.default?.toDoubleOrNull()
            p.name.uppercase() in HEAT && if (default == null) "TEMP" in p.name.uppercase() else default >= 100
        }
    }
}
