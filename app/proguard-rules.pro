# ez-vcard: the classes for vCards as HTML and JSON are not used, their libraries are left out.
-dontwarn com.fasterxml.jackson.**
-dontwarn freemarker.**
-dontwarn org.jsoup.**

# ez-vcard finds the known values of a parameter by reflection over the constants of its class,
# and creates unknown ones through a constructor.
-keepclassmembers,allowobfuscation class ezvcard.VCardDataType {
    public static final ezvcard.VCardDataType *;
}
-keepclassmembers,allowobfuscation class * extends ezvcard.parameter.VCardParameter {
    public static final <fields>;
    <init>(java.lang.String);
    <init>(java.lang.String, ezvcard.VCardVersion[]);
}