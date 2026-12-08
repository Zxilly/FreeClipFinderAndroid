package com.example.freeclipfinder.di

import android.content.Context
import androidx.room.Room
import com.example.freeclipfinder.BuildConfig
import com.example.freeclipfinder.data.PairingDatabase
import com.example.freeclipfinder.data.ServerConfiguration
import com.example.freeclipfinder.protocol.LoginEndpoints
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object FinderModule {
  @Provides @Singleton
  fun servers(): ServerConfiguration {
    val port = BuildConfig.FINDER_MOCK_PORT
    if (port == 0) return ServerConfiguration()
    val base = "http://127.0.0.1:$port"
    return ServerConfiguration(base, "$base/nearby/findnetwork/v1/", LoginEndpoints(base, base, base, base))
  }

  @Provides @Singleton
  fun database(@ApplicationContext context: Context): PairingDatabase =
    Room.databaseBuilder(context, PairingDatabase::class.java, "pairing-keys.db")
      .addMigrations(PairingDatabase.MIGRATION_1_2).build()

  @Provides fun keys(database: PairingDatabase) = database.keys()
}
