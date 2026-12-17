// use an integer for version numbers
version = 1

android {
    namespace = "com.pimpbunny"
}

cloudstream {
    language    = "en"
    authors     = listOf("clearpath-mind")

    description = "Looking for the hottest content on the internet? PimpBunny brings you the hottest porn videos and lets you chat with the content creators."

    /**
    * Status int as the following:
    * 0: Down
    * 1: Ok
    * 2: Slow
    * 3: Beta only
    * */
    status = 1 // will be 3 if unspecified

    // List of video source types. Users are able to filter for extensions in a given category.
    // You can find a list of avaliable types here:
    // https://recloudstream.github.io/cloudstream/html/app/com.lagradost.cloudstream3/-tv-type/index.html
    tvTypes = listOf("NSFW")
    iconUrl = "https://t2.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL&url=https://pimpbunny.com/&size=128"
}

dependencies {
    // jsoup 1.22.2 annotates nullable returns with jspecify; it is not
    // transitively on the compile classpath, so declare it explicitly.
    implementation("org.jspecify:jspecify:1.0.0")
}
