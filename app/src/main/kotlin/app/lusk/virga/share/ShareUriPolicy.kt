package app.lusk.virga.share

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/**
 * Decides which shared addresses Virga is willing to open.
 *
 * The share screen is exported, so any app can hand it any address. Opening
 * one with Virga's own permissions would let another app slip Virga's private
 * files (a `file://` path, or an address from Virga's own provider) into an
 * upload. Only `content://` addresses served by some other app are accepted.
 */

/**
 * Lower-cases an authority and drops a user prefix (`0@authority`) and a port,
 * so every spelling Android resolves to the same provider compares equal.
 */
internal fun normalizeAuthority(raw: String?): String =
    raw.orEmpty().substringAfterLast('@').substringBefore(':').trim().lowercase()

/** True when [authority] belongs to one of Virga's own providers. */
internal fun isOwnAuthority(authority: String?, ownAuthorities: Set<String>, packageName: String): Boolean {
    val normalized = normalizeAuthority(authority)
    if (normalized.isEmpty()) return true // no provider named: never open it
    val pkg = packageName.lowercase()
    return normalized in ownAuthorities || normalized == pkg || normalized.startsWith("$pkg.")
}

/**
 * True when [uri] is a `content://` address that no provider of this app serves.
 * Both the decoded and the raw authority are checked, so percent-encoding cannot
 * hide an own-provider address.
 */
internal fun isShareableUri(uri: Uri, ownAuthorities: Set<String>, packageName: String): Boolean {
    if (!"content".equals(uri.scheme, ignoreCase = true)) return false
    return !isOwnAuthority(uri.authority, ownAuthorities, packageName) &&
        !isOwnAuthority(uri.encodedAuthority, ownAuthorities, packageName)
}

/** Result of screening a batch of shared addresses. */
internal data class ScreenedUris(val accepted: List<Uri>, val rejectedCount: Int)

internal fun screenUris(uris: List<Uri>, ownAuthorities: Set<String>, packageName: String): ScreenedUris {
    val accepted = uris.filter { isShareableUri(it, ownAuthorities, packageName) }
    return ScreenedUris(accepted, uris.size - accepted.size)
}

/** Authorities of every provider declared by this app (including libraries' providers). */
internal fun ownProviderAuthorities(context: Context): Set<String> =
    try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
        }
        info.providers.orEmpty()
            .flatMap { it.authority.orEmpty().split(';') }
            .map(::normalizeAuthority)
            .filter { it.isNotEmpty() }
            .toSet()
    } catch (_: PackageManager.NameNotFoundException) {
        emptySet()
    }

/** Convenience wrapper binding [context]'s own providers and package name. */
internal fun isShareableUri(context: Context, uri: Uri): Boolean =
    isShareableUri(uri, ownProviderAuthorities(context), context.packageName)
