package com.tealamore.kthd.screenshots

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.tealamore.kthd.R
import com.tealamore.kthd.databinding.FragmentActiveTaskBinding
import com.tealamore.kthd.databinding.FragmentCompletedTasksBinding
import com.tealamore.kthd.databinding.FragmentConsentBinding
import com.tealamore.kthd.databinding.FragmentCreateTaskBinding
import com.tealamore.kthd.databinding.FragmentHomeBinding
import com.tealamore.kthd.databinding.FragmentPermissionBinding
import com.tealamore.kthd.databinding.FragmentSettingsBinding
import com.tealamore.kthd.databinding.ItemCompletedTaskBinding
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Draws each screen participants see, with sample content, to a PNG in `app/build/screenshots/`.
 * CI uploads them as the "screenshots" artifact, so a change to a layout can be looked at
 * without a phone. Each screen is its layout under the app's toolbar, filled in the way its
 * fragment fills it; the system status bar isn't drawn.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
open class ScreenRenderTest {

    /** Added to each file name, so the dark versions sit beside the light ones. */
    protected open val suffix = ""

    // A real AppCompat activity, so buttons and other widgets inflate as the app's Material
    // versions, the way they do inside MainActivity.
    private val activity: AppCompatActivity by lazy {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_KTHD)
        controller.setup().get()
    }
    private val context: Context get() = activity
    private val inflater: LayoutInflater get() = activity.layoutInflater

    private fun render(name: String, title: String, content: View) {
        val metrics = context.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val screen = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(android.R.attr.colorBackground))
        }
        val appBar = AppBarLayout(context)
        val toolbar = MaterialToolbar(context).apply { this.title = title }
        appBar.addView(toolbar, ViewGroup.LayoutParams.MATCH_PARENT, actionBarSize())
        screen.addView(appBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        screen.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        activity.setContentView(screen)
        // Let text field labels and other animations settle.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        // Two passes so lists and constraint chains settle.
        repeat(2) {
            screen.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            screen.layout(0, 0, width, height)
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        screen.draw(Canvas(bitmap))

        val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        assertTrue("$name drew nothing", pixels.distinct().size > 1)

        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name$suffix.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun themeColor(attr: Int): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return value.data
    }

    private fun actionBarSize(): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarSize, value, true)
        return TypedValue.complexToDimensionPixelSize(value.data, context.resources.displayMetrics)
    }

    @Test
    fun consent() {
        val binding = FragmentConsentBinding.inflate(inflater)
        render("1_consent", "Consent Required", binding.root)
    }

    @Test
    fun permission() {
        val binding = FragmentPermissionBinding.inflate(inflater)
        render("2_permission", "Permission Required", binding.root)
    }

    @Test
    fun home() {
        val binding = FragmentHomeBinding.inflate(inflater)
        render("3_home", context.getString(R.string.home_fragment_label), binding.root)
    }

    @Test
    fun createTask() {
        val binding = FragmentCreateTaskBinding.inflate(inflater)
        binding.editTaskLabel.setText("Write the methods section")
        binding.switchFocusedTask.isChecked = true
        render("4_create_task", context.getString(R.string.create_task_fragment_label), binding.root)
    }

    @Test
    fun activeTask() {
        val binding = FragmentActiveTaskBinding.inflate(inflater)
        binding.textActiveTaskLabel.text = "Write the methods section"
        binding.textActiveTaskDescription.text = ""
        binding.chipFocusedTask.visibility = View.VISIBLE
        binding.textActiveTaskTimer.text = "00:23:41"
        render("5_active_task", "Active Task", binding.root)
    }

    @Test
    fun completedTasks() {
        val binding = FragmentCompletedTasksBinding.inflate(inflater)
        val rows = listOf(
            Triple("Write the methods section", "9:05 AM" to "9:48 AM", "43m 12s"),
            Triple("Read two papers on habit change", "10:15 AM" to "11:02 AM", "47m 3s"),
            Triple("Reply to lab email", "1:30 PM" to "1:41 PM", "11m 40s")
        )
        binding.recyclerCompletedTasks.layoutManager = LinearLayoutManager(context)
        binding.recyclerCompletedTasks.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = rows.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(ItemCompletedTaskBinding.inflate(inflater, parent, false).root) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                // The same text CompletedTasksFragment shows.
                val item = ItemCompletedTaskBinding.bind(holder.itemView)
                val (label, times, duration) = rows[position]
                item.textLabel.text = label
                item.textStartTime.text = "Started: ${times.first}"
                item.textEndTime.text = "Ended: ${times.second}"
                item.textDuration.text = "Duration: $duration"
            }
        }
        render("6_completed_tasks", "Completed Tasks", binding.root)
    }

    @Test
    fun settings() {
        val binding = FragmentSettingsBinding.inflate(inflater)
        binding.textAndroidId.text = context.getString(R.string.android_id_label, "3f9a1c27b84e5d06")
        render("7_settings", "Settings", binding.root)
    }
}

/** The same screens in dark mode. */
@Config(sdk = [34], qualifiers = "w393dp-h852dp-night-xhdpi")
class ScreenRenderNightTest : ScreenRenderTest() {
    override val suffix = "_dark"
}
