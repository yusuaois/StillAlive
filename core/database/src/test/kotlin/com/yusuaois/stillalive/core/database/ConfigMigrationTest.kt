package com.yusuaois.stillalive.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** `config.db` keeps the user's layout and enablement across schema versions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigMigrationTest {

    private val file: File = InstrumentationRegistry.getInstrumentation().targetContext.getDatabasePath("config-migration-test.db")
        .also { it.parentFile?.mkdirs() }

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = InstrumentationRegistry.getInstrumentation(),
        file = file,
        driver = AndroidSQLiteDriver(),
        databaseClass = ConfigDatabase::class,
    )

    private fun SQLiteConnection.rows(sql: String): List<List<String>> = prepare(sql).use { stmt ->
        buildList { while (stmt.step()) add((0 until stmt.getColumnCount()).map { stmt.getText(it) }) }
    }

    @Test
    fun `version 1 to 2 keeps the dashboard and the enablement and adds the script tables`() {
        helper.createDatabase(1).apply {
            execSQL("INSERT INTO dashboard_widgets (owner, widget_id, position, spec) VALUES ('user', 'user-1', 0, '{\"id\":\"user-1\",\"preset\":\"kpi\",\"title\":\"Reminders\"}')")
            execSQL("INSERT INTO dashboard_seeded (owner) VALUES ('core')")
            execSQL("INSERT INTO plugin_enablement (plugin, enabled) VALUES ('hydration', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(2)
        assertThat(db.rows("SELECT owner, widget_id, position FROM dashboard_widgets")).containsExactly(listOf("user", "user-1", "0"))
        assertThat(db.rows("SELECT plugin, enabled FROM plugin_enablement")).containsExactly(listOf("hydration", "0"))
        assertThat(db.rows("SELECT COUNT(*) FROM scripts")).containsExactly(listOf("0"))
        assertThat(db.rows("SELECT COUNT(*) FROM script_logs")).containsExactly(listOf("0"))
        db.close()
    }

    @Test
    fun `version 2 to 3 adds per-widget seeding`() {
        helper.createDatabase(2).apply {
            execSQL("INSERT INTO dashboard_widgets (owner, widget_id, position, spec) VALUES ('hydration', 'hydration-next', 0, '{\"id\":\"hydration-next\",\"preset\":\"countdown\",\"title\":\"Next\"}')")
            execSQL("INSERT INTO dashboard_seeded (owner) VALUES ('hydration')")
            close()
        }
        val db = helper.runMigrationsAndValidate(3)
        assertThat(db.rows("SELECT owner, widget_id FROM dashboard_widgets")).containsExactly(listOf("hydration", "hydration-next"))
        assertThat(db.rows("SELECT owner FROM dashboard_seeded")).containsExactly(listOf("hydration"))
        assertThat(db.rows("SELECT COUNT(*) FROM dashboard_seeded_widgets")).containsExactly(listOf("0"))
        db.close()
    }
}
