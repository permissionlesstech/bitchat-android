package com.bitchat.android.di

import android.content.Context
import com.bitchat.android.panic.PanicMarker
import com.bitchat.android.panic.PanicOutcome
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * The panic marker both clients inject: one for the process, so the identity holder sees a marker
 * the panic set even when its file could not be written. Only the phone ever sets it.
 */
@Module
@InstallIn(SingletonComponent::class)
object PanicModule {

    @Provides
    @Singleton
    fun providePanicMarker(@ApplicationContext context: Context): PanicMarker = PanicMarker(context)

    @Provides
    fun providePanicOutcome(@ApplicationContext context: Context): PanicOutcome = PanicOutcome(context)
}
