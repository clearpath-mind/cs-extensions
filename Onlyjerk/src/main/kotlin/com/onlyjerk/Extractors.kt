package com.onlyjerk

import com.lagradost.cloudstream3.extractors.LuluStream

// OnlyJerk's current LuluStream-family mirror. The upstream registry
// covers luluvdo.com/lulustream.com/kinoger.pw but not luplaylu.com,
// whose /dl embed flow matches LuluStream (verified live).
class Luplaylu : LuluStream() {
    override var mainUrl = "https://luplaylu.com"
}
