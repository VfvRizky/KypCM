package kyp.cm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.themeColor(attr: Int, fallback: Int): Int = MaterialColors.getColor(this, attr, fallback)

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Kyp CM", text))
    toast(tr("Link disalin", "Link copied"))
}

fun Context.rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
    cornerRadius = dp(radiusDp).toFloat()
    setColor(color)
}

fun Context.iconButton(res: Int, desc: String, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
    setImageResource(res)
    contentDescription = desc
    val tv = TypedValue()
    context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
    setBackgroundResource(tv.resourceId)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    setOnClickListener { onClick() }
}

/** Minimal RecyclerView adapter built from two lambdas. */
class SimpleList<T>(
    private val create: (ViewGroup) -> View,
    private val bind: (View, T) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var items: List<T> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    override fun getItemCount() = items.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(create(parent)) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) =
        bind(holder.itemView, items[position])
}
