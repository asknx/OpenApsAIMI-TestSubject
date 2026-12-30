package app.aaps.di.metro

import android.content.Context
import app.aaps.core.interfaces.di.MetroMemberInjector
import app.aaps.implementation.maintenance.migration.FileKeyValueStore
import app.aaps.core.objects.di.CoreObjectsGraph
import app.aaps.database.di.DatabaseConfig
import app.aaps.di.ExternalOptionsOverride
import app.aaps.settingsstore.AndroidStorage
import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.SupervisorJob
import org.mockito.Answers
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * There is nothing to stub: the graph builds everything.
 * demand, and Metro only calls the ones the graph under test actually reaches - so a test says what it
 * cares about and nothing else.
 * This is the only way to reach a feature graph from a test now. They are `@GraphExtension`s, so they
 * cannot be created on their own - which is the point of the restructure, and is why the constraints
 * and source graph tests live in this module rather than beside their graphs.
 */
fun testRoot(): AppRootGraph {
    // AndroidStorage keeps the first store for the JVM lifetime, beyond Mockito's per-test cleanup.
    AndroidStorage.useForTests(FileKeyValueStore())
    // Graph tests inspect bindings. Keep startup jobs queued so they cannot open the Android DB
    // or outlive the test on a background dispatcher.
    val scope = CoroutineScope(StandardTestDispatcher() + SupervisorJob())
    val context = mock<Context>(defaultAnswer = Answers.RETURNS_MOCKS)
    // getSystemService(String) has an erased return type. The auditor registers its channel at construction.
    val notifications = mock<android.app.NotificationManager>()
    whenever(context.getSystemService(Context.NOTIFICATION_SERVICE)).thenReturn(notifications)
    return createGraphFactory<AppRootGraph.Factory>().create(
        scope,
        context,
        // Nothing in a plain-JVM graph test injects members or opens the database, and no test wants a
        // forced external option - these are the inert values for all three.
        mock<MetroMemberInjector>(defaultAnswer = Answers.RETURNS_MOCKS),
        DatabaseConfig.IN_MEMORY,
        ExternalOptionsOverride.NONE,
        CoreObjectsGraph
    )
}
