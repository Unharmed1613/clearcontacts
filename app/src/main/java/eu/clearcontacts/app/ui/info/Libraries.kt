package eu.clearcontacts.app.ui.info

/** A license whose whole text is in [file], in assets/licenses. */
enum class License(val title: String, val file: String) {
    APACHE("Apache License 2.0", "apache-2.0.txt"),
    EZ_VCARD("BSD 2-Clause License", "ez-vcard.txt"),
    VINNIE("MIT License", "vinnie.txt"),
    PROTOBUF("BSD 3-Clause License", "protobuf.txt"),
    THREETEN("BSD 3-Clause License", "threeten.txt"),
}

/** Something in the app that others have made. [holder] is as they write it themselves. */
class Library(val name: String, val holder: String, val license: License)

/**
 * All that the release build is made of. LibrariesTest fails if a new dependency is missing here; what a library has taken
 * over from others, named as "library: other", has to be looked up in its files.
 */
val LIBRARIES = listOf(
    Library("AndroidX", "The Android Open Source Project", License.APACHE),
    Library("DataStore: Protocol Buffers", "Copyright 2008 Google Inc.", License.PROTOBUF),
    Library("ez-vcard", "Copyright (c) 2012-2026, Michael Angstadt", License.EZ_VCARD),
    Library(
        "ez-vcard: Apache Commons Codec",
        "This product includes software developed at The Apache Software Foundation (https://www.apache.org/).",
        License.APACHE,
    ),
    Library("Guava ListenableFuture", "Copyright (C) 2007 The Guava Authors", License.APACHE),
    Library("JetBrains Java Annotations", "JetBrains Team", License.APACHE),
    Library("JSpecify", "Copyright 2018-2020 The JSpecify Authors", License.APACHE),
    Library("Kotlin", "Copyright 2010-2024 JetBrains s.r.o and respective authors and developers", License.APACHE),
    Library("Kotlin: ThreeTen", "Copyright (c) 2007-present, Stephen Colebourne & Michael Nascimento Santos", License.THREETEN),
    Library("kotlinx.coroutines, kotlinx.serialization, AtomicFU", "JetBrains Team", License.APACHE),
    Library("Okio", "Square, Inc.", License.APACHE),
    Library("vinnie", "Copyright (c) 2016 Michael Angstadt", License.VINNIE),
    Library(
        "vinnie: Apache Commons Codec",
        "This product includes software developed at The Apache Software Foundation (https://www.apache.org/).",
        License.APACHE,
    ),
)

private val LIST_ITEM = Regex("""(\*|\d+\.|\([a-z]\)) .*""")

/** The paragraphs of a license [text], whose lines are broken for a wide screen. */
fun paragraphs(text: String): List<String> = buildList {
    var isNew = true
    text.lines().map { it.trim() }.forEach { line ->
        when {
            line.isEmpty() -> isNew = true
            isNew || LIST_ITEM.matches(line) -> {
                add(line)
                isNew = false
            }
            else -> add("${removeAt(lastIndex)} $line")
        }
    }
}
