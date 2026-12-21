# Add project specific ProGuard rules here.
# 青龙面板 Retrofit + kotlinx-serialization

-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.autopanel.**$$serializer { *; }
-keepclassmembers class com.autopanel.** {
    *** Companion;
}
-keepclasseswithmembers class com.autopanel.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Retrofit
-keepattributes Signature
-keepattributes *Annotation*
-keep class retrofit2.** { *; }
-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# BC resolves <algorithm>$Mappings and the JCA service classes by name.
# Limit reflective entry points to PKCS#12, X.509 and TLS, leaving the crypto
# implementations and JSSE code eligible for shrinking and optimization.
-keep,allowoptimization class org.bouncycastle.jcajce.provider.keystore.PKCS12$Mappings,
    org.bouncycastle.jcajce.provider.keystore.pkcs12.PKCS12KeyStoreSpi$*,
    org.bouncycastle.jcajce.provider.asymmetric.X509$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.x509.*,
    org.bouncycastle.jcajce.provider.asymmetric.EC$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.ec.*,
    org.bouncycastle.jcajce.provider.asymmetric.RSA$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.rsa.*,
    org.bouncycastle.jcajce.provider.asymmetric.EdEC$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.edec.*,
    org.bouncycastle.jcajce.provider.asymmetric.MLDSA$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.mldsa.*,
    org.bouncycastle.jcajce.provider.asymmetric.MLKEM$Mappings,
    org.bouncycastle.jcajce.provider.asymmetric.mlkem.*,
    org.bouncycastle.jcajce.provider.digest.SHA*,
    org.bouncycastle.jcajce.provider.symmetric.PBE*,
    org.bouncycastle.jcajce.provider.symmetric.AES*,
    org.bouncycastle.jcajce.provider.symmetric.DESede*,
    org.bouncycastle.jcajce.provider.symmetric.RC2*,
    org.bouncycastle.jcajce.provider.symmetric.ChaCha*,
    org.bouncycastle.jcajce.provider.symmetric.Poly1305*,
    org.bouncycastle.jcajce.provider.symmetric.TLSKDF*,
    org.bouncycastle.jcajce.provider.symmetric.HKDF*,
    org.bouncycastle.jcajce.provider.drbg.DRBG* {
    public <init>();
}
