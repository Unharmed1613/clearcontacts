package eu.clearcontacts.app.info

import eu.clearcontacts.app.R

private val EzVcard = InfoLicense("BSD 2-Clause (ez-vcard)", R.raw.license_ez_vcard)
private val Vinnie = InfoLicense("MIT (vinnie)", R.raw.license_vinnie)
private val ThreeTen = InfoLicense("BSD 3-Clause (ThreeTen)", R.raw.license_threeten)

/**
 * What the shared info page (InfoScreen.kt) shows about this app. LibrariesTest fails if a dependency of the release build is
 * missing here; what a library has taken over from others has to be looked up in its files.
 */
val ThisApp = InfoApp(
    name = "clearcontacts",
    icon = R.drawable.ic_launcher_foreground,
    websiteLanguages = setOf(
        "en", "ar", "de", "es", "fr", "hi", "id", "it", "nl", "pl", "pt-br", "ru", "sl", "tr", "uk", "zh-hans", "zh-hant",
    ),
    libraries = listOf(
        InfoLibrary("Jetpack Compose, Material 3", Apache2),
        InfoLibrary(
            "AndroidX Activity, Annotation, Arch Core, Autofill, Collection, Concurrent, Core, CustomView, DataStore, Emoji2, " +
                "ExifInterface, Graphics, Interpolator, Lifecycle, Navigation, NavigationEvent, ProfileInstaller, SavedState, " +
                "Startup, Tracing, VersionedParcelable, Window",
            Apache2,
        ),
        InfoLibrary("Kotlin Standard Library", Apache2),
        InfoLibrary("ThreeTen (in the Kotlin Standard Library)", ThreeTen),
        InfoLibrary("kotlinx.atomicfu, kotlinx.coroutines, kotlinx.serialization", Apache2),
        InfoLibrary("JetBrains Annotations", Apache2),
        InfoLibrary("Guava ListenableFuture", Apache2),
        InfoLibrary("JSpecify", Apache2),
        InfoLibrary("Okio", Apache2),
        InfoLibrary("Protocol Buffers (AndroidX DataStore)", Protobuf),
        InfoLibrary("ez-vcard", EzVcard),
        InfoLibrary("vinnie", Vinnie),
        InfoLibrary("Apache Commons Codec (in ez-vcard and vinnie), developed at The Apache Software Foundation", Apache2),
    ),
)
