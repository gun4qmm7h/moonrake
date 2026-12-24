package app.moonrake
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w412dp-h915dp-xxhdpi")
class ToolchainTest {
    @get:Rule val rule = createComposeRule()
    @Test fun renders() {
        rule.setContent { Box(Modifier.fillMaxSize().background(Color(0xFF07090D))) { Text("45%", color = Color.White, fontSize = 72.sp, fontFamily = FontFamily(Font(R.font.figtree_light, FontWeight.Light))) } }
        rule.onRoot().captureRoboImage("build/toolchain.png")
    }
}
