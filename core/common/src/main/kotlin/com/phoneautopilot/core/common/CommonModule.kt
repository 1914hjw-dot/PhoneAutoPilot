package com.phoneautopilot.core.common

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt bindings for :core:common abstractions.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CommonModule {
    @Binds
    @Singleton
    abstract fun bindDispatcherProvider(impl: DefaultDispatcherProvider): DispatcherProvider

    @Binds
    @Singleton
    abstract fun bindAppClock(impl: SystemAppClock): AppClock

    @Binds
    @Singleton
    abstract fun bindDeviceStateProvider(impl: AndroidDeviceStateProvider): DeviceStateProvider
}
