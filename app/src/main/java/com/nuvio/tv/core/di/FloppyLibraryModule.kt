package com.nuvio.tv.core.di

import com.nuvio.tv.data.floppy.AuthStoreFloppyLibraryAccount
import com.nuvio.tv.data.floppy.FloppyApiSavedTitlesRemote
import com.nuvio.tv.data.floppy.FloppyLibraryAccount
import com.nuvio.tv.data.floppy.FloppySavedTitlesRemote
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Wiring private to the Floppy library source, kept out of the shared tracking module. */
@Module
@InstallIn(SingletonComponent::class)
abstract class FloppyLibraryModule {
    @Binds
    abstract fun bindFloppyLibraryAccount(account: AuthStoreFloppyLibraryAccount): FloppyLibraryAccount

    @Binds
    abstract fun bindFloppySavedTitlesRemote(remote: FloppyApiSavedTitlesRemote): FloppySavedTitlesRemote
}
