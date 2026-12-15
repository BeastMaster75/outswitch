package com.outswitch.policy

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

fun interface InstalledPackagesProvider {
    fun getInstalledPackages(): Set<String>
}

class AndroidInstalledPackagesProvider(
    private val packageManager: PackageManager,
) : InstalledPackagesProvider {
    override fun getInstalledPackages(): Set<String> {
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledApplications(flags)
        }
        return apps
            .filter { (it.flags and ApplicationInfo.FLAG_INSTALLED) != 0 }
            .mapTo(mutableSetOf()) { it.packageName }
    }
}
