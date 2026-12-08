package com.example.freeclipfinder.protocol

import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlinx.io.writeLongLe

internal fun wireBytes(writeFields: Sink.() -> Unit): ByteArray =
  Buffer().apply(writeFields).readByteArray()

internal fun ByteArray.wireSource(): Buffer = Buffer().apply { write(this@wireSource) }

internal fun Source.readOctet(): Int = readByte().toInt() and 0xff

internal fun Sink.writeOctet(value: Int) = writeByte(value.toByte())

internal fun le64(value: Long): ByteArray = wireBytes { writeLongLe(value) }
