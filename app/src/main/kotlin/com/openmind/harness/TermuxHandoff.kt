package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/** Local operator handoff. Never registered for chat or MCP dispatch. */
internal object TermuxHandoff {
    private const val PKG = "com.termux"
    // Official TermuxConstants at v0.118.3. The GitHub release test key is publicly shared; never trust it.
    private val fdroid = decode("228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42")
    private val play = decode("738f0a30a04d3c8a1be304af18d0779bcf3ea88fb60808f657a3521861c2ebf9")

    @JvmStatic fun offer(host: Activity) {
        AlertDialog.Builder(host).setTitle("Open Termux?")
            .setMessage("Switch to your installed Termux app. You type directly in its terminal. No commands, files, chat text or credentials will be sent.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open") { _, _ -> open(host) }.show().withCanonicalStage()
    }

    private fun open(host: Activity) {
        val pm = host.packageManager
        val unavailable = "Termux is not installed or is unavailable in this Android profile."
        val detail = try {
            pm.getApplicationInfo(PKG, 0)
            if (!hasTrustedSigner(pm)) {
                "This Termux installation has an unrecognized signer. Open it yourself from your launcher if you trust it."
            } else {
                val safe = foregroundIntent(pm.getLaunchIntentForPackage(PKG)?.component)
                if (safe != null) {
                    host.startActivity(safe)
                    return
                }
                "Termux has no available launcher activity."
            }
        } catch (_: PackageManager.NameNotFoundException) {
            unavailable
        } catch (_: ActivityNotFoundException) {
            unavailable
        } catch (_: SecurityException) {
            "Android could not verify or open Termux."
        } catch (_: NoSuchAlgorithmException) {
            "Android could not verify or open Termux."
        }
        AlertDialog.Builder(host).setTitle("Termux unavailable").setMessage(detail)
            .setPositiveButton("OK", null).show().withCanonicalStage()
    }

    @JvmStatic fun foregroundIntent(component: ComponentName?): Intent? {
        if (component == null || component.packageName != PKG) return null
        // Fresh foreground-only intent, never reusing launcher extras, flags, data or clip.
        return Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Suppress("DEPRECATION")
    private fun hasTrustedSigner(pm: PackageManager): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return pm.hasSigningCertificate(PKG, fdroid, PackageManager.CERT_INPUT_SHA256) ||
                pm.hasSigningCertificate(PKG, play, PackageManager.CERT_INPUT_SHA256)
        }
        val signer = pm.getPackageInfo(PKG, PackageManager.GET_SIGNATURES).signatures?.singleOrNull()
            ?: return false
        return trustedDigest(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()))
    }

    @JvmStatic fun trustedDigest(digest: ByteArray?): Boolean =
        digest != null && (digest.contentEquals(fdroid) || digest.contentEquals(play))

    private fun decode(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
