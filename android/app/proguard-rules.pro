# VirtualExchange – reguły R8 dla wydania.
# Aplikacja nie używa refleksji ani serializacji przez adnotacje; biblioteki (OkHttp, Compose, korutyny)
# dostarczają własne reguły. Tu tylko drobne optymalizacje i wyciszenie ostrzeżeń.

# Logi diagnostyczne niższego poziomu nie trafiają do wydania (ostrzeżenia i błędy zostają).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Opcjonalne zależności OkHttp, których nie dołączamy.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Czytelne ślady stosu w zgłoszeniach błędów.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Silnik VX: metody JNI
-keep class pl.virtualexchange.vxengine.VxNative { native <methods>; }
