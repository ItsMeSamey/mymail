package app.smallthings.email.android

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MailPackageContractTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @Test
    fun launcherResolvesToTheInstalledMailActivity() {
        val targetPackage = target.packageName
        check(targetPackage in setOf("app.smallthings.email.debug", "app.smallthings.email.nativeqa")) {
            "Unexpected target package: $targetPackage"
        }
        check(instrumentation.context.packageName == "$targetPackage.test") {
            "Unexpected instrumentation package: ${instrumentation.context.packageName}"
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(target.packageName)
        val activities = target.packageManager.queryIntentActivities(launcher, 0)
        check(activities.any {
            it.activityInfo.name == "app.smallthings.email.app.common.MainActivity" && it.activityInfo.exported
        }) { "No exported Mail launcher resolved for $launcher" }
    }

    @Test
    fun existingWidgetsResolveTheirProviderMetadataAndLayout() {
        fun assertProvider(className: String, metadata: Int, layout: Int) {
            val component = ComponentName(target.packageName, "app.smallthings.email.android.widget.provider.$className")
            val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
            val receiver = target.packageManager.getReceiverInfo(component, flags)
            check(!receiver.exported) { "$className was exported" }
            val resource = receiver.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)
            check(resource == metadata) { "$className declared metadata $resource, expected $metadata" }
            target.resources.getXml(resource).use { xml ->
                xml.nextTag()
                check(xml.name == "appwidget-provider") { "Unexpected widget metadata root: ${xml.name}" }
                val initialLayout = xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "initialLayout", 0)
                check(initialLayout == layout) { "$className declared layout $initialLayout, expected $layout" }
            }
        }
        assertProvider("MessageListWidgetProvider", R.xml.message_list_widget_info, R.layout.message_list_widget_loading)
        assertProvider("UnreadWidgetProvider", R.xml.unread_widget_info, R.layout.unread_widget_layout)
    }
}
