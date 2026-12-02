package com.bitchat.android.di

import android.content.Context
import com.bitchat.android.panic.AppProcessRestarter
import com.bitchat.android.panic.DebugSandboxWipeHooks
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.SandboxWipe
import com.bitchat.android.panic.SandboxWipeRunner
import com.bitchat.android.testhook.ProcessRestartObserver
import com.bitchat.android.testhook.SandboxWipeObserver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * Debug builds run the same sandbox wipe, wrapped so a device test can look at the sandbox the
 * moment it returns ([SandboxWipeObserver]) and adb can fail or pause it ([DebugSandboxWipeHooks]).
 * They run the same restart too, unless a device test, which dies with its process, has asked to
 * be told instead ([ProcessRestartObserver]). The release source set binds both directly.
 */
@Module
@InstallIn(SingletonComponent::class)
object PanicWipeBindingModule {
    @Provides
    fun provideSandboxWipe(@ApplicationContext context: Context): SandboxWipeRunner {
        val wipe = SandboxWipe(context)
        val hooked = DebugSandboxWipeHooks.wrap { wipe.run() }
        return SandboxWipeRunner {
            hooked.run().also { result -> SandboxWipeObserver.afterWipe?.invoke(result) }
        }
    }

    @Provides
    fun provideRestarter(restarter: AppProcessRestarter): ProcessRestarter = ProcessRestarter { onlyIfInFront ->
        ProcessRestartObserver.onRestart?.invoke(onlyIfInFront) ?: restarter.restart(onlyIfInFront)
    }
}
