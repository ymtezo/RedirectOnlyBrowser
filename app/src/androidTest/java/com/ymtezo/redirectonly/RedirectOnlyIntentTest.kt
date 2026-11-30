package com.ymtezo.redirectonly

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side checks for the app's reason to exist: it must stay invisible to
 * the launcher while still answering VIEW intents like a browser.
 */
@RunWith(AndroidJUnit4::class)
class RedirectOnlyIntentTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val pkg: String get() = context.packageName

    @Test
    fun exposesNoLauncherEntry() {
        val launcher = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(pkg)
        assertEquals(
            emptyList<Any>(),
            context.packageManager.queryIntentActivities(launcher, 0)
        )
    }

    @Test
    fun resolvesViewIntentToBrowserActivity() {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(pkg)
        val resolved = context.packageManager.queryIntentActivities(view, 0)
        assertTrue(resolved.any { it.activityInfo.name == BrowserActivity::class.java.name })
    }

    @Test
    fun isEligibleAsSystemBrowser() {
        // Android collapses unscoped http/https queries to the current browser
        // role holder, so other candidates never appear in that list on a device
        // that already has a default browser. Eligibility is therefore checked
        // the way the role picker does: the ROLE_BROWSER must exist on the
        // device and our activity must resolve the BROWSABLE https intent.
        val roleManager = context.getSystemService(android.app.role.RoleManager::class.java)
        assertTrue(roleManager.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER))
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(pkg)
        val resolved = context.packageManager.queryIntentActivities(
            view, android.content.pm.PackageManager.GET_RESOLVED_FILTER
        )
        assertTrue(resolved.any { it.activityInfo.packageName == pkg && it.filter != null })
    }

    @Test
    fun customTabsServiceIsBindable() {
        val service = Intent("android.support.customtabs.action.CustomTabsService").setPackage(pkg)
        val resolved = context.packageManager.queryIntentServices(service, 0)
        assertTrue(resolved.any { it.serviceInfo.name == RedirectOnlyCustomTabsService::class.java.name })
    }
}
