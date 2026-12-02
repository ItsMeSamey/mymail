package app.smallthings.email.android

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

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
        fun assertProvider(
            className: String,
            metadata: Int,
            layout: Int,
            exported: Boolean = false,
            hiddenFromPicker: Boolean = false,
        ) {
            val component = ComponentName(target.packageName, className)
            val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
            val receiver = target.packageManager.getReceiverInfo(component, flags)
            check(receiver.exported == exported) { "Unexpected export policy for $className" }
            val resource = receiver.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)
            check(resource == metadata) { "$className declared metadata $resource, expected $metadata" }
            target.resources.getXml(resource).use { xml ->
                var event = xml.eventType
                while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) {
                    event = xml.next()
                }
                check(event == XmlPullParser.START_TAG) { "Widget metadata has no root element" }
                check(xml.name == "appwidget-provider") { "Unexpected widget metadata root: ${xml.name}" }
                val androidNamespace = "http://schemas.android.com/apk/res/android"
                val initialLayout = xml.getAttributeResourceValue(androidNamespace, "initialLayout", 0)
                check(initialLayout == layout) { "$className declared layout $initialLayout, expected $layout" }
                val features = xml.getAttributeIntValue(androidNamespace, "widgetFeatures", 0)
                val hidden = features and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0
                check(hidden == hiddenFromPicker) { "Unexpected widget picker visibility for $className" }
            }
        }
        assertProvider(
            "app.smallthings.email.android.widget.provider.MessageListWidgetProvider",
            R.xml.message_list_widget_info,
            R.layout.message_list_widget_loading,
        )
        if (BuildConfig.BUILD_TYPE in setOf("debug", "delivery")) {
            assertProvider(
                "app.smallthings.email.feature.widget.message.list.MessageListWidgetReceiver",
                R.xml.message_list_glance_widget_info,
                R.layout.message_list_widget_loading,
                exported = true,
                hiddenFromPicker = true,
            )
        }
        assertProvider(
            "app.smallthings.email.android.widget.provider.UnreadWidgetProvider",
            R.xml.unread_widget_info,
            R.layout.unread_widget_layout,
        )
    }
}
