package dev.zxilly.freeclipfinder.data

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PairingDataModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): PairingDatabase = Room.databaseBuilder(context, PairingDatabase::class.java, "pairing-keys.db")
        .addMigrations(PairingDatabase.MIGRATION_1_2).build()

    @Provides fun keys(database: PairingDatabase) = database.keys()
}
