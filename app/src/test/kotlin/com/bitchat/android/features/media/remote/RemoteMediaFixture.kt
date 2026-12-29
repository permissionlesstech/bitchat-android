package com.bitchat.android.features.media.remote

/** Synthetic file sealed with Apple CryptoKit and described with Swift's JSONEncoder, as on iOS. */
internal object RemoteMediaFixture {
    const val PLAINTEXT = "synthetic media"
    const val BLOB_HEX =
        "a0a1a2a3a4a5a6a7a8a9aaab956112592dae76d60145eab66313a1c50db93adc09aa08c68ff3daeb8d6ea6"
    const val CIPHER_SHA256 = "1d082d866f459c8ebed95c2442eae5df3a369319717ffd0f4315db380b926c49"
    const val PLAIN_SHA256 = "690758e29609deeb256114e268bd1ede8c4e77eb2406044e4943433a52a8598d"
    const val KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
    const val URL = "https://media.example.com/$CIPHER_SHA256.bin"
    const val MARKER =
        "[bitchat-media:v1:eyJoIjoiMWQwODJkODY2ZjQ1OWM4ZWJlZDk1YzI0NDJlYWU1ZGYzYTM2OTMxOTcxN2ZmZD" +
        "BmNDMxNWRiMzgwYjkyNmM0OSIsImsiOiJBQUVDQXdRRkJnY0lDUW9MREEwT0R4QVJFaE1VRlJZWEdCa2FHeHdkSG" +
        "g4IiwibSI6ImltYWdlXC9qcGVnIiwibiI6InBob3RvLmpwZyIsInAiOiI2OTA3NThlMjk2MDlkZWViMjU2MTE0ZT" +
        "I2OGJkMWVkZThjNGU3N2ViMjQwNjA0NGU0OTQzNDMzYTUyYTg1OThkIiwicyI6MTUsInUiOiJodHRwczpcL1wvbW" +
        "VkaWEuZXhhbXBsZS5jb21cLzFkMDgyZDg2NmY0NTljOGViZWQ5NWMyNDQyZWFlNWRmM2EzNjkzMTk3MTdmZmQwZj" +
        "QzMTVkYjM4MGI5MjZjNDkuYmluIiwidiI6MX0]"
}
