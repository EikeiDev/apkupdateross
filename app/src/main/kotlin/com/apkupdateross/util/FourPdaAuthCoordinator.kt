package com.apkupdateross.util

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import com.apkupdateross.R
import com.apkupdateross.data.snack.TextSnack
import com.apkupdateross.ui.activity.FourPdaLoginActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class FourPdaAuthCoordinator(
    private val session: FourPdaSession,
    private val snackBar: SnackBar,
    private val stringer: Stringer
) {
    data class LoginResult(
        val cookies: String,
        val memberId: String,
        val userAgent: String
    )

    private data class Pending(
        val id: Long,
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var result: LoginResult? = null
    )

    private val lock = Any()
    private val nextId = AtomicLong(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var foregroundActivity = WeakReference<Activity>(null)
    private var pending: Pending? = null
    @Volatile private var lastCancelledElapsedMs: Long = 0L

    fun attach(activity: Activity) {
        synchronized(lock) {
            foregroundActivity = WeakReference(activity)
        }
    }

    fun detach(activity: Activity) {
        synchronized(lock) {
            if (foregroundActivity.get() === activity) {
                foregroundActivity.clear()
            }
        }
    }

    fun launchLoginFromUi(context: Context, initialUrl: String = FourPdaLoginActivity.AUTH_URL) {
        val intent = FourPdaLoginActivity.intent(
            context = context,
            requestId = -1L,
            initialUrl = initialUrl,
            sessionExpired = false
        ).apply {
            if (context !is Activity) {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(intent) }
    }

    fun requestLogin(
        initialUrl: String = FourPdaLoginActivity.AUTH_URL,
        sessionExpired: Boolean = true
    ): LoginResult? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null

        var ownsRequest = false
        val activity: Activity?
        val request: Pending
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (lastCancelledElapsedMs > 0L && now - lastCancelledElapsedMs < CANCEL_COOLDOWN_MS) {
                return null
            }
            val existing = pending
            if (existing != null) {
                request = existing
                activity = null
            } else {
                activity = foregroundActivity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                if (activity == null) return null
                request = Pending(nextId.getAndIncrement())
                session.clear(clearWebViewAuthCookies = false)
                pending = request
                ownsRequest = true
            }
        }

        if (ownsRequest) {
            activity?.runOnUiThread {
                runCatching {
                    activity.startActivity(
                        FourPdaLoginActivity.intent(
                            context = activity,
                            requestId = request.id,
                            initialUrl = initialUrl,
                            sessionExpired = sessionExpired
                        )
                    )
                }.onFailure {
                    cancel(request.id)
                }
            }
        }

        val completed = request.latch.await(5, TimeUnit.MINUTES)
        synchronized(lock) {
            if (pending === request) pending = null
        }
        return request.result.takeIf { completed }
    }

    fun complete(
        requestId: Long,
        cookies: String,
        memberId: String,
        userAgent: String
    ) {
        session.saveSession(cookies = cookies, memberId = memberId, userAgent = userAgent)
        snackBar.snackBar(scope, TextSnack(stringer.get(R.string.fourpda_login_success)))
        val request = synchronized(lock) {
            lastCancelledElapsedMs = 0L
            pending?.takeIf { requestId >= 0L && it.id == requestId }
        } ?: return
        request.result = LoginResult(cookies, memberId, userAgent)
        request.latch.countDown()
    }

    fun cancel(requestId: Long) {
        val request = synchronized(lock) {
            lastCancelledElapsedMs = SystemClock.elapsedRealtime()
            pending?.takeIf { requestId >= 0L && it.id == requestId }
        } ?: return
        request.latch.countDown()
    }

    private companion object {
        const val CANCEL_COOLDOWN_MS = 10_000L
    }
}
