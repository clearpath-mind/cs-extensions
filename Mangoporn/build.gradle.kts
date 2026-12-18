// use an integer for version numbers
version = 6

android {
    namespace = "com.mangoporn"
}

cloudstream {
    language    = "en"
    authors     = listOf("clearpath-mind")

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
    iconUrl = "https://mangoporn.net/wp-content/uploads/spt-brand/icon-192-64571e0c.png"
}

dependencies {
    // jsoup 1.22.2 annotates nullable returns with jspecify; it is not
    // transitively on the compile classpath, so declare it explicitly.
    implementation("org.jspecify:jspecify:1.0.0")
    // MangoAyarlar settings dialog (AppCompatActivity + RecyclerView).
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
}
