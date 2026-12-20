# Gson reads and writes this stored payload through reflection, by field name. Renaming a field
# changes the JSON key, and the delivered-message IDs stored under the old key are dropped.
# Applied to every app that includes this module.
-keep class com.bitchat.android.services.SeenMessageStore$StorePayload { *; }
