package com.myownplayer.app.scan

import java.io.File

/**
 * Punto único de acceso al almacenamiento. Una variante para Google Play solo tendría
 * que ofrecer otra implementación (MediaStore más carpetas elegidas).
 */
interface MusicSource {
    fun hasAccess(): Boolean
    fun files(filter: ScanFilter): Sequence<File>
    /** Fecha en que el sistema vio cada archivo por primera vez, en milisegundos. */
    fun createdDates(): Map<String, Long>
}
