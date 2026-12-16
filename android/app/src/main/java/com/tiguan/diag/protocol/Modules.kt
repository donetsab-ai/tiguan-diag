package com.tiguan.diag.protocol

import java.util.Locale

data class ModuleDef(val addr: Int, val name: String)

/** Логические адреса блоков Tiguan 5N (PQ35, 2009) и их названия. */
object Modules {
    val LIST: List<ModuleDef> = listOf(
        ModuleDef(0x01, "Двигатель (J623)"),
        ModuleDef(0x02, "АКПП (J217)"),
        ModuleDef(0x03, "ABS / ESP (J104)"),
        ModuleDef(0x08, "Climatronic / отопитель (J255)"),
        ModuleDef(0x09, "Бортовая сеть (J519)"),
        ModuleDef(0x15, "Подушки безопасности (J234)"),
        ModuleDef(0x16, "Рулевое колесо (J527)"),
        ModuleDef(0x17, "Комбинация приборов (J285)"),
        ModuleDef(0x19, "Гейтвей (J533)"),
        ModuleDef(0x25, "Иммобилайзер (J334)"),
        ModuleDef(0x2E, "Медиаплеер 3 (J650)"),
        ModuleDef(0x36, "Сиденье водителя (J136)"),
        ModuleDef(0x37, "Сиденье пассажира (J521)"),
        ModuleDef(0x42, "Дверь водителя (J386)"),
        ModuleDef(0x44, "Усилитель рулевого управления (J500)"),
        ModuleDef(0x46, "Центральная система комфорта (J393)"),
        ModuleDef(0x52, "Дверь переднего пассажира (J387)"),
        ModuleDef(0x53, "Стояночный тормоз (J540)"),
        ModuleDef(0x55, "Корректор фар (J431)"),
        ModuleDef(0x56, "Магнитола (J503)"),
        ModuleDef(0x62, "Дверь задняя левая (J388)"),
        ModuleDef(0x65, "Контроль давления в шинах (J502)"),
        ModuleDef(0x72, "Дверь задняя правая (J389)"),
        ModuleDef(0x76, "Парктроник (J446)"),
        ModuleDef(0x77, "Телефон (J412)"),
    )

    private val NAMES: Map<Int, String> = LIST.associate { it.addr to it.name }

    fun name(addr: Int): String = NAMES[addr] ?: "Блок 0x%02X".format(Locale.ROOT, addr)
}