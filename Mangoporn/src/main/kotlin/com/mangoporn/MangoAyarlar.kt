// Ported from Kraptor123/Cs-GizliKeyif Mangoporn (by kraptor).

package com.mangoporn

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import org.json.JSONArray

object MangoAyarlar {
    private const val PREFS_PREFIX = "Mangoporn_"
    const val ALL_CATEGORIES_ORDER_KEY = "${PREFS_PREFIX}ALL_order"

    private const val COLOR_BLACK = "#000000"
    private const val COLOR_WHITE = "#FFFFFF"

    private val defaultCategories = listOf(
        "" to "Latest Release",
        "?filter=most-viewed" to "Most Viewed",
        "?filter=longest" to "Longest",
        "?filter=popular" to "Top Rated",
        "movies/random"    to "Random Contents",
        "movies/genre/18-teens" to "18+ Teens",
        "movies/genre/all-girl" to "All Girl",
        "movies/genre/all-sex" to "All Sex",
        "movies/genre/anal" to "Anal",
        "movies/genre/asian" to "Asian",
        "movies/genre/bbc" to "BBC",
        "movies/genre/bbw" to "BBW",
        "movies/genre/big-boobs" to "Big Boobs",
        "movies/genre/big-butt" to "Big Butt",
        "movies/genre/big-cocks" to "Big Cocks",
        "movies/genre/bdsm" to "BDSM",
        "movies/genre/blondes" to "Blondes",
        "movies/genre/blowjobs" to "Blowjobs",
        "movies/genre/bondage" to "Bondage",
        "movies/genre/cuckolds" to "Cuckolds",
        "movies/genre/cumshots" to "Cumshots",
        "movies/genre/deep-throat" to "Deep Throat",
        "movies/genre/double-anal" to "Double Anal",
        "movies/genre/double-penetration" to "Double Penetration",
        "movies/genre/facials" to "Facials",
        "movies/genre/family-roleplay" to "Family Roleplay",
        "movies/genre/fantasy" to "Fantasy",
        "movies/genre/fetish" to "Fetish",
        "movies/genre/france" to "French",
        "movies/genre/free-use" to "FreeUSE",
        "movies/genre/gangbang" to "Gangbang",
        "movies/genre/germany" to "German",
        "movies/genre/gonzo" to "Gonzo",
        "movies/genre/group-sex" to "Group Sex",
        "movies/genre/interracial" to "Interracial",
        "movies/genre/lesbian" to "Lesbian",
        "movies/genre/lingerie" to "Lingerie",
        "movies/genre/mature" to "Mature",
        "movies/genre/milf" to "MILF",
        "movies/genre/parody" to "Parody",
        "movies/genre/pregnant" to "Pregnant",
        "movies/genre/public-sex" to "Public Sex",
        "movies/genre/redheads" to "Red Heads",
        "movies/genre/russian" to "Russian",
        "movies/genre/small-tits" to "Small Tits",
        "movies/genre/squirting" to "Squirting",
        "movies/genre/stockings" to "Stockings",
        "movies/genre/swallowing" to "Swallowing",
        "movies/genre/swingers" to "Swingers",
        "movies/genre/threesomes" to "Threesomes",
        "movies/genre/wives" to "Wives",
        "movies/studios/21-sextury-video" to "21 Sextury",
        "movies/studios/3rd-degree" to "3RD Degree",
        "movies/studios/adam-eve" to "Adam & Eve",
        "movies/studios/amk-empire" to "AMK Empire",
        "movies/studios/bang-bros-productions" to "Bang Bros Productions",
        "movies/studios/brazzers" to "Brazzers",
        "movies/studios/bluebird-films" to "Bluebird Films",
        "movies/studios/cento-x-cento" to "CentoXCento",
        "movies/studios/combat-zone" to "Combat Zone",
        "movies/studios/ddf-network" to "DDF Network",
        "movies/studios/devils-film" to "Devil’s Film",
        "movies/studios/digital-playground" to "Digital Playground",
        "movies/studios/digital-sin" to "Digital Sin",
        "movies/studios/diabolic-video" to "Diabolic Video",
        "movies/studios/elegant-angel" to "Elegant Angel",
        "movies/studios/evil-angel" to "Evil Angel",
        "movies/studios/evasive-angles" to "Evasive Angles",
        "movies/studios/fun-movies" to "Fun Movies Studio",
        "movies/studios/ggg" to "GGG",
        "movies/studios/girlfriends-films" to "Girlfriends Films",
        "movies/studios/hustler" to "Hustler",
        "movies/studios/jules-jordan-video" to "Jules Jordan",
        "movies/studios/lethal-hardcore" to "Lethal Hardcore",
        "movies/studios/magma-film" to "Magma Film",
        "movies/studios/marc-dorcel" to "Marc Dorcel",
        "movies/studios/mmv" to "MMV",
        "movies/studios/mofos" to "MOFOS",
        "movies/studios/naughty-america" to "Naughty America",
        "movies/studios/new-sensations" to "New Sensations",
        "movies/studios/paradise-film" to "Paradise Film",
        "movies/studios/penthouse" to "Penthouse",
        "movies/studios/porn-pros" to "Porn Pros",
        "movies/studios/private" to "Private",
        "movies/studios/reality-kings" to "Reality Kings",
        "movies/studios/team-skeet" to "Team Skeet",
        "movies/studios/united-house-brands" to "United House Brands",
        "movies/studios/wicked-pictures" to "Wicked Pictures",
        "movies/studios/white-ghetto" to "White Ghetto",
        "movies/studios/zero-tolerance" to "Zero Tolerance",
        "trending/" to "Trending",
        "movies/genre/indian" to "Indian",
        "movies/studios/asia-bootleg" to "Asia Bootleg",
        "movies/genre/bathroom" to "Bathroom",
        "movies/genre/tattoos" to "Tattoos"
    ) + (1980..2025).filter { it !in setOf(1980, 1986, 1987) }.map { "movies/year/$it" to "$it" }.sortedBy { it.second.lowercase() }

    private val defaultEnabledNames = setOf(
        "Latest Release", "Most Viewed", "Longest", "Top Rated", "Random Contents"
    )

    private fun dpToPx(c: Context, dp: Int): Int {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), c.resources.displayMetrics).toInt()
    }

    fun getOrderedAndEnabledCategories(): List<Pair<String, String>> {
        val allCats = defaultCategories
        val allCategoryNames = allCats.map { it.second }
        val orderedNames = getOrderedCategories(ALL_CATEGORIES_ORDER_KEY, allCategoryNames)
        return orderedNames
            .filter { name -> isCategoryEnabled(name) }
            .mapNotNull { name -> allCats.find { it.second == name } }
    }

    fun isCategoryEnabled(categoryName: String): Boolean {
        val key = "${PREFS_PREFIX}${categoryName}_enabled"
        return when (getKey<String>(key)) {
            "true"  -> true
            "false" -> false
            else    -> defaultEnabledNames.contains(categoryName)
        }
    }

    fun setCategoryEnabled(categoryName: String, enabled: Boolean) {
        setKey("${PREFS_PREFIX}${categoryName}_enabled", enabled.toString())
    }

    fun getOrderedCategories(key: String, defaultList: List<String>): List<String> {
        val savedOrderJson: String? = getKey(key)
        return if (savedOrderJson != null) {
            try {
                val jsonArray = JSONArray(savedOrderJson)
                val savedList = (0 until jsonArray.length()).map { jsonArray.getString(it) }
                val defaultSet = defaultList.toSet()
                val validSavedList = savedList.filter { it in defaultSet }
                val newItems = defaultList.filter { it !in validSavedList }
                validSavedList + newItems
            } catch (_: Exception) {
                defaultList
            }
        } else {
            defaultList
        }
    }

    fun setOrderedCategories(key: String, list: List<String>) {
        val jsonArray = JSONArray().apply { list.forEach { put(it) } }
        setKey(key, jsonArray.toString())
    }

    fun resetAllSettings() {
        setKey(ALL_CATEGORIES_ORDER_KEY, null)
        defaultCategories.forEach { (_, name) ->
            setKey("${PREFS_PREFIX}${name}_enabled", null)
        }
    }

    fun showSettingsDialog(activity: AppCompatActivity, onSave: () -> Unit) {
        SettingsManager(activity, onSave).show()
    }

    private class SettingsManager(val context: AppCompatActivity, val onSave: () -> Unit) {
        private var dialog: AlertDialog? = null
        private lateinit var adapter: CategoryAdapter

        private val focusTextColorList = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_focused),
                intArrayOf(-android.R.attr.state_focused)
            ),
            intArrayOf(
                Color.parseColor(COLOR_BLACK),
                Color.parseColor(COLOR_WHITE)
            )
        )

        fun show() {
            val mainLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor(COLOR_BLACK))
                setPadding(dpToPx(context, 16), dpToPx(context, 16), dpToPx(context, 16), dpToPx(context, 16))
                isFocusable = false
                isClickable = false
            }

            val title = TextView(context).apply {
                text = "Categories"
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(COLOR_WHITE))
                gravity = Gravity.CENTER
                setPadding(0, dpToPx(context, 12), 0, dpToPx(context, 12))
                isFocusable = false
            }
            mainLayout.addView(title)

            adapter = CategoryAdapter(context) { name, enabled ->
                setCategoryEnabled(name, enabled)
                refreshList()
            }

            val rv = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                this.adapter  = this@SettingsManager.adapter
                setPadding(dpToPx(context, 8), 0, dpToPx(context, 8), 0)
                clipToPadding = false
                isFocusable   = false
                isClickable   = false
                layoutParams  = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            mainLayout.addView(rv)

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dpToPx(context, 12), 0, dpToPx(context, 8))
                gravity = Gravity.CENTER
                isFocusable = false
                isClickable = false
            }

            val btnReset = createActionButton("Reset") {
                resetAllSettings()
                refreshList()
            }
            val btnSave = createActionButton("Save and Exit") {
                onSave()
                dialog?.dismiss()
            }

            footer.addView(btnReset)
            footer.addView(btnSave)
            mainLayout.addView(footer)

            dialog = AlertDialog.Builder(context)
                .setView(mainLayout)
                .setCancelable(true)
                .setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        onSave()
                        dialog?.dismiss()
                        true
                    } else {
                        false
                    }
                }
                .create()

            dialog?.show()

            val window = dialog?.window
            val displayMetrics = context.resources.displayMetrics
            window?.setLayout((displayMetrics.widthPixels * 0.92).toInt(), (displayMetrics.heightPixels * 0.88).toInt())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(0f)
            window?.setBackgroundDrawable(ColorDrawable(Color.parseColor(COLOR_BLACK)))

            refreshList()
        }

        private fun createActionButton(txt: String, onClick: (View) -> Unit) = Button(context).apply {
            text = txt
            setTextColor(focusTextColorList)
            setTypeface(null, Typeface.BOLD)
            textSize = 14f
            isFocusable = true
            isClickable = true
            background = createBWDrawable(radiusPx = dpToPx(context, 24))
            layoutParams = LinearLayout.LayoutParams(0, dpToPx(context, 48), 1f).apply {
                marginStart = dpToPx(context, 8)
                marginEnd   = dpToPx(context, 8)
            }
            setOnClickListener { onClick(it) }
        }

        private fun refreshList() {
            val names        = defaultCategories.map { it.second }
            val ordered      = getOrderedCategories(ALL_CATEGORIES_ORDER_KEY, names)
            val enabledList  = ordered.filter { isCategoryEnabled(it) }
            val disabledList = ordered.filter { !isCategoryEnabled(it) }
            val sortedList   = enabledList + disabledList
            adapter.setList(sortedList)
        }

        private fun createBWDrawable(radiusPx: Int): Drawable {
            val focusedDrawable = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_WHITE))
                cornerRadius = radiusPx.toFloat()
            }
            val normalDrawable = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_BLACK))
                cornerRadius = radiusPx.toFloat()
            }
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focusedDrawable)
                addState(intArrayOf(), normalDrawable)
            }
        }

        private inner class CategoryAdapter(val ctx: Context, val onCheckedChange: (String, Boolean) -> Unit) : RecyclerView.Adapter<CategoryAdapter.ViewHolder>() {
            private val items = mutableListOf<String>()

            fun setList(newList: List<String>) {
                items.clear()
                items.addAll(newList)
                notifyDataSetChanged()
            }

            inner class ViewHolder(v: View, val cb: CheckBox, val up: Button, val down: Button) : RecyclerView.ViewHolder(v)

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity     = Gravity.CENTER_VERTICAL
                    val p       = dpToPx(ctx, 4)
                    setPadding(p, p, p, p)
                    val m       = dpToPx(ctx, 4)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        setMargins(m, m, m, m)
                    }
                    isFocusable = false
                    isClickable = false
                }

                val cb = CheckBox(ctx).apply {
                    setTextColor(focusTextColorList)
                    buttonTintList = ColorStateList(
                        arrayOf(
                            intArrayOf(android.R.attr.state_checked),
                            intArrayOf(-android.R.attr.state_checked)
                        ),
                        intArrayOf(
                            Color.parseColor(COLOR_WHITE),
                            Color.parseColor("#888888")
                        )
                    )
                    textSize    = 16f
                    isFocusable = true
                    isClickable = true
                    val p       = dpToPx(ctx, 8)
                    setPadding(p, p, p, p)
                    background  = createBWDrawable(radiusPx = dpToPx(ctx, 8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(cb)

                val bSize = dpToPx(ctx, 44)
                val up = Button(ctx).apply {
                    text        = "▲"
                    setTextColor(focusTextColorList)
                    textSize    = 16f
                    setTypeface(null, Typeface.BOLD)
                    isFocusable = true
                    isClickable = true
                    background  = createBWDrawable(radiusPx = dpToPx(ctx, 22))
                    layoutParams = LinearLayout.LayoutParams(bSize, bSize).apply {
                        marginStart = dpToPx(ctx, 6)
                        marginEnd   = dpToPx(ctx, 4)
                    }
                }
                row.addView(up)

                val down = Button(ctx).apply {
                    text        = "▼"
                    setTextColor(focusTextColorList)
                    textSize    = 16f
                    setTypeface(null, Typeface.BOLD)
                    isFocusable = true
                    isClickable = true
                    background  = createBWDrawable(radiusPx = dpToPx(ctx, 22))
                    layoutParams = LinearLayout.LayoutParams(bSize, bSize)
                }
                row.addView(down)

                return ViewHolder(row, cb, up, down)
            }

            override fun getItemCount(): Int = items.size

            override fun onBindViewHolder(holder: ViewHolder, position: Int) {
                val name = items[position]

                holder.cb.setOnCheckedChangeListener(null)
                holder.cb.text      = name
                holder.cb.isChecked = isCategoryEnabled(name)

                holder.cb.setOnCheckedChangeListener { _, isChecked ->
                    onCheckedChange(name, isChecked)
                }

                holder.up.setOnClickListener { move(holder.adapterPosition, holder.adapterPosition - 1) }
                holder.down.setOnClickListener { move(holder.adapterPosition, holder.adapterPosition + 1) }
            }

            private fun move(from: Int, to: Int) {
                if (from < 0 || to !in items.indices) return
                val item = items.removeAt(from)
                items.add(to, item)
                notifyItemMoved(from, to)
                setOrderedCategories(ALL_CATEGORIES_ORDER_KEY, items)
            }
        }
    }
}
