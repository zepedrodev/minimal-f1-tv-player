# Keep Media3 DRM / reflection surfaces used by ExoPlayer.
-keepclassmembers class androidx.media3.** { *; }

# EncryptedSharedPreferences / Tink (security-crypto).
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }

# Optional Tink deps referenced only by unused KeysDownloader paths.
-dontwarn com.google.api.client.http.GenericUrl
-dontwarn com.google.api.client.http.HttpHeaders
-dontwarn com.google.api.client.http.HttpRequest
-dontwarn com.google.api.client.http.HttpRequestFactory
-dontwarn com.google.api.client.http.HttpResponse
-dontwarn com.google.api.client.http.HttpTransport
-dontwarn com.google.api.client.http.javanet.NetHttpTransport$Builder
-dontwarn com.google.api.client.http.javanet.NetHttpTransport
-dontwarn org.joda.time.Instant
