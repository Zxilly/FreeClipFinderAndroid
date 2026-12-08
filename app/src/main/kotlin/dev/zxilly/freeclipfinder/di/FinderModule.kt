package dev.zxilly.freeclipfinder.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.zxilly.freeclipfinder.BuildConfig
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.ServerConfiguration
import dev.zxilly.freeclipfinder.protocol.LoginEndpoints
import dev.zxilly.freeclipfinder.protocol.PairingGateway
import io.ktor.http.Url
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object FinderModule {
    @Provides @Singleton
    fun servers(): ServerConfiguration {
        val port = BuildConfig.FINDER_MOCK_PORT
        if (port == 0) return ServerConfiguration()
        val address = "http://127.0.0.1:$port"
        val base = Url(address)
        return ServerConfiguration(base, Url("$address/nearby/findnetwork/v1/"), LoginEndpoints(base, base, base, base))
    }

    @Provides fun pairing(repository: FinderRepository): PairingGateway = repository
}
