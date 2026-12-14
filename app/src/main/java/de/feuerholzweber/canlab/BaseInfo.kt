package de.feuerholzweber.canlab

/** Index-Belegung von requestCarBaseInfo() (int[82]) laut MainUI-Code. */
object BaseInfo {
    private val names: Array<String> = Array(82) { "?" }.also { n ->
        n[0] = "Gültig"; n[1] = "Tempo-Einheit"; n[2] = "Tempo"; n[3] = "Drehzahl"; n[4] = "Kühlwasser"
        for (i in 5..9) n[i] = "Reifendruck ${i - 4}"
        n[10] = "Verbrauch-Einheit"; n[11] = "Ø-Verbrauch"; n[12] = "Momentanverbrauch"
        n[13] = "Reichweite"; n[14] = "Kilometerstand"; n[15] = "Batterie"; n[16] = "Distanz-Einheit"
        n[17] = "Blinker links"; n[18] = "Blinker rechts"; n[19] = "Gurt Fahrer"; n[20] = "Fernlicht"
        n[21] = "Abblendlicht"; n[22] = "Fußbremse"; n[23] = "Handbremse"; n[24] = "Gang"
        n[25] = "Beleuchtung"; n[26] = "Warnlampe"; n[27] = "Nebel 1"; n[28] = "Nebel 2"
        n[29] = "Syyl"; n[30] = "Lqywd"; n[31] = "Jyyl"; n[32] = "Dqyl"; n[33] = "Syyw (Restkraftst.?)"
        n[34] = "Zcbz"; n[35] = "div. 35"; n[36] = "Gurt Beifahrer"; n[37] = "Getriebeöltemp"
        n[38] = "Heckklappe"; n[39] = "Ø-Tempo"; n[40] = "Fahrstrecke 1"; n[41] = "Fahrstrecke 2"
        for (i in 42..58) n[i] = "VIN ${i - 41}"
        n[59] = "Standlicht"; n[60] = "Wischer"; n[61] = "Tür VL"; n[62] = "Tür VR"; n[63] = "Tür HL"
        n[64] = "Tür HR"; n[65] = "Kofferraum"; n[66] = "Haube"; n[67] = "Außentemp"; n[68] = "Öltemp"
        n[69] = "Verriegelt"; n[70] = "Laden"; n[71] = "Warnstatus"; n[72] = "ACC"; n[73] = "Motorlaufzeit"
        n[74] = "Ansaugtemp"; n[75] = "Gaspedal"; n[76] = "Service-km"; n[77] = "SOC"; n[78] = "Fahrmodus"
        n[79] = "Gurt hinten L"; n[80] = "Gurt hinten M"; n[81] = "Gurt hinten R"
    }

    fun name(i: Int): String = if (i in names.indices) names[i] else "?"

    fun fmt(i: Int, v: Int): String = when {
        v == 65535 -> "65535 (ungültig)"
        i in 42..58 && v in 32..126 -> "$v '${v.toChar()}'"
        else -> v.toString()
    }
}
