# kotlinx.serialization: keep generated serializers for the API models.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class app.freefall.mobile.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
