# AiDEX client components

The files under `plugins/source/src/androidMain/kotlin/tk/glucodata/drivers/aidex/native` are from [GlucoDroid/app, commit a03437fc4384ca794880a83a18e8322231a99e2f](https://github.com/GlucoDroid/app/tree/a03437fc4384ca794880a83a18e8322231a99e2f/Common/src/main/java/tk/glucodata/drivers/aidex/native). The upstream file headers describe the JugglucoNG and iGlucco lineage. The upstream GPL v3 license is in [COPYING](COPYING). Source files are retained with their package and headers, with normalized whitespace.

- `data/DataClasses.kt`
- `protocol/AiDexParser.kt`
- `protocol/AiDexOpcodes.kt`
- `crypto/Crc16CcittFalse.kt`
- `protocol/AiDexKeyExchange.kt`
- `crypto/SerialCrypto.kt`
- `crypto/AesCfb128.kt`
- `protocol/AiDexCommandBuilder.kt`
- `crypto/Crc8Maxim.kt`

The AAPS integration in `app.aaps.plugins.source.aidexble` is separate. It uses ordinary pairing for a transmitter chosen by its owner, plus read operations for metadata, current values and history. It does not activate a sensor, reset it, set calibration, alter the transmitter clock or change its operating parameters. No upstream Android application, account or stored pairing data is imported.

The integration is experimental. The device model, clock, alarms, history and reconnection behavior require hardware validation before use for therapy.
