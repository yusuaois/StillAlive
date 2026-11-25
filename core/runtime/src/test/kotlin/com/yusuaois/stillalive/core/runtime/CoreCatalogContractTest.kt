package com.yusuaois.stillalive.core.runtime

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.datahub.DataCatalog
import org.junit.Test
import java.io.File

/** Every ID the core publishes is listed in the data contract document. */
class CoreCatalogContractTest {

    private val contract = File(requireNotNull(System.getProperty("stillalive.dataContract"))).readText()

    @Test
    fun `every core ID is documented`() {
        val ids = CoreCatalog.states.map { it.id.value } + CoreCatalog.events.map { it.type.value } +
            CoreCatalog.metrics.map { it.id.value } + CoreCatalog.streams.map { it.id }
        val missing = ids.filterNot { id ->
            "`$id`" in contract || (id.startsWith("core.reminder.") && "`.${id.removePrefix("core.reminder.")}`" in contract)
        }
        assertThat(missing).isEmpty()
    }

    @Test
    fun `the core catalog registers without conflicts`() {
        val catalog = DataCatalog()
        CoreCatalog.registerInto(catalog)
        assertThat(catalog.states).hasSize(CoreCatalog.states.size)
        assertThat(catalog.events.map { it.type.value }).contains("core.reminder.auto_resolved")
    }
}
