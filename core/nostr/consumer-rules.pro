# Gson reads and writes these classes through reflection, by field name. Renaming or removing a
# field changes the JSON: the geocoder's response no longer parses, and a stored channel
# selection no longer reads back after an update. Applied to every app that includes this module.
-keep class com.bitchat.android.geohash.OpenStreetMapGeocoderProvider$OsmResponse { *; }
-keep class com.bitchat.android.geohash.OpenStreetMapGeocoderProvider$OsmAddress { *; }
-keep class com.bitchat.android.geohash.LocationChannelManager$PersistedChannel { *; }
