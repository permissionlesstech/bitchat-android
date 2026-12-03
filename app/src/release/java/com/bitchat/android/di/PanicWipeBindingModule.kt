package com.bitchat.android.di

import android.content.Context
import com.bitchat.android.panic.AppProcessRestarter
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.SandboxWipe
import com.bitchat.android.panic.SandboxWipeRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * Release builds run the sandbox wipe as it is, and the restart every panic ends in, which a quit
 * the app was opened during ends in too. Debug builds wrap both for device tests.
 */
@Module
@InstallIn(SingletonComponent::class)
object PanicWipeBindingModule {
    @Provides
    fun provideSandboxWipe(@ApplicationContext context: Context): SandboxWipeRunner =
        SandboxWipeRunner(SandboxWipe(context)::run)

    @Provides
    fun provideRestarter(restarter: AppProcessRestarter): ProcessRestarter = restarter
}
